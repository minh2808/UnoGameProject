package com.ptit.uno.server.control;

import com.ptit.uno.model.*;
import com.ptit.uno.protocol.*;
import com.ptit.uno.server.dao.MatchDAO;
import com.ptit.uno.server.dao.UserDAO;

import java.util.*;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

/**
 * GameManager: Trọng tài quản lý toàn bộ vòng lặp và luật chơi bài UNO cho một phòng đấu.
 * Xử lý: Xào bài 108 lá, chia bài, bắt luật, timer đếm ngược 15s (hết giờ tự bốc bài),
 * xử người còn lại thắng luôn khi đối thủ ngắt kết nối / thoát bàn (không dùng Bot).
 */
public class GameManager {
    private final Room room;
    private final ServerControl serverControl;
    private final UserDAO userDAO;
    private final MatchDAO matchDAO;

    private List<Card> drawPile;     // Nọc bài rút
    private List<Card> discardPile;  // Nọc bài đã đánh
    private GameState gameState;
    private int totalTurnsCount;

    // Nhật ký hành động của ván (ghi vào bảng match_action khi ván kết thúc)
    private final List<MatchAction> actionLog = new ArrayList<MatchAction>();
    private int turnNumber; // Số thứ tự lượt đi hiện tại (bắt đầu từ 1)

    private ScheduledExecutorService timerExecutor;
    private ScheduledFuture<?> timerTask;

    public GameManager(Room room, ServerControl serverControl) {
        this.room = room;
        this.serverControl = serverControl;
        this.userDAO = new UserDAO();
        this.matchDAO = new MatchDAO();
        this.timerExecutor = Executors.newSingleThreadScheduledExecutor();
    }

    /**
     * Bắt đầu ván chơi: Tạo bộ bài 108 lá, xào, chia 7 lá cho mỗi người.
     */
    public synchronized void startGame() {
        totalTurnsCount = 0;
        turnNumber = 1;
        actionLog.clear();
        initDeck();

        // Chia cho mỗi người 7 lá bài
        for (Player p : room.getPlayers()) {
            p.getHand().clear();
            p.setUno(false);
            for (int i = 0; i < 7; i++) {
                p.addCard(drawCardFromDeck());
            }
            serverControl.sendHandUpdate(p.getUserId(), p.getHand());
            logAction(p, MatchAction.DEAL, null, 0, p.getUsername() + " được chia 7 lá bài");
        }

        // Bốc lá bài đầu tiên lật lên bàn (chỉ cho phép lá SỐ)
        Card firstCard;
        do {
            firstCard = drawCardFromDeck();
            CardValue val = firstCard.getValue();
            // Nếu không phải lá số (Nghĩa là ordinal > NINE), thì nhét lại xuống đáy nọc (vị trí 0) và bốc lá khác
            if (val.ordinal() > CardValue.NINE.ordinal()) {
                drawPile.add(0, firstCard);
            } else {
                break;
            }
        } while (true);

        discardPile = new ArrayList<Card>();
        discardPile.add(firstCard);

        GameState initialState = new GameState();
        initialState.setRoomId(room.getId());
        initialState.setTopCard(firstCard);
        initialState.setActiveColor(firstCard.getColor());
        initialState.setCurrentTurnSeat(0); // Ghế 0 đi trước
        initialState.setDirection(1);
        initialState.setDrawPileCount(drawPile.size());
        initialState.setLastActionLog("Trận đấu bắt đầu! Lá bài khởi đầu: " + firstCard);
        this.gameState = initialState;

        room.setStatus(Room.STATUS_PLAYING);

        startTurnTimer();
        broadcastGameState();
    }

    /**
     * Khởi tạo bộ bài 108 lá chuẩn luật UNO quốc tế.
     */
    private void initDeck() {
        drawPile = new ArrayList<Card>();
        int idCounter = 1;

        CardColor[] normalColors = {CardColor.RED, CardColor.YELLOW, CardColor.GREEN, CardColor.BLUE};

        for (CardColor c : normalColors) {
            // Mỗi màu có 1 lá số 0
            drawPile.add(new Card("c_" + (idCounter++), c, CardValue.ZERO));

            // Mỗi màu có 2 lá từ 1 đến 9
            CardValue[] numbers = {CardValue.ONE, CardValue.TWO, CardValue.THREE, CardValue.FOUR,
                    CardValue.FIVE, CardValue.SIX, CardValue.SEVEN, CardValue.EIGHT, CardValue.NINE};
            for (CardValue val : numbers) {
                drawPile.add(new Card("c_" + (idCounter++), c, val));
                drawPile.add(new Card("c_" + (idCounter++), c, val));
            }

            // Mỗi màu có 2 lá chức năng: SKIP, REVERSE, DRAW_TWO
            CardValue[] actions = {CardValue.SKIP, CardValue.REVERSE, CardValue.DRAW_TWO};
            for (CardValue val : actions) {
                drawPile.add(new Card("c_" + (idCounter++), c, val));
                drawPile.add(new Card("c_" + (idCounter++), c, val));
            }
        }

        // 4 lá Wild và 4 lá Wild Draw Four
        for (int i = 0; i < 4; i++) {
            drawPile.add(new Card("c_" + (idCounter++), CardColor.WILD, CardValue.WILD));
            drawPile.add(new Card("c_" + (idCounter++), CardColor.WILD, CardValue.WILD_DRAW_FOUR));
        }

        Collections.shuffle(drawPile);
    }

    private Card drawCardFromDeck() {
        if (drawPile.isEmpty()) {
            // Xào lại từ discardPile nếu nọc rút đã hết
            if (discardPile.size() > 1) {
                Card top = discardPile.remove(discardPile.size() - 1);
                drawPile.addAll(discardPile);
                discardPile.clear();
                discardPile.add(top);
                Collections.shuffle(drawPile);
            } else {
                return null;
            }
        }
        return drawPile.remove(drawPile.size() - 1);
    }

    /**
     * Xử lý yêu cầu đánh bài từ một người chơi.
     */
    public synchronized boolean handlePlayCard(int userId, Card cardToPlay, CardColor chosenColor) {
        Player player = room.getPlayer(userId);
        if (player == null || player.getSeatNumber() != gameState.getCurrentTurnSeat()) {
            return false; // Không đúng lượt
        }

        // Tìm lá bài thực sự trên tay
        Card foundCard = null;
        for (Card c : player.getHand()) {
            if (c.equals(cardToPlay) || (c.getColor() == cardToPlay.getColor() && c.getValue() == cardToPlay.getValue())) {
                foundCard = c;
                break;
            }
        }

        if (foundCard == null) return false;

        // Bắt luật: Kiểm tra lá bài có hợp lệ không
        if (!foundCard.canPlayOn(gameState.getTopCard(), gameState.getActiveColor())) {
            return false;
        }

        // Nước đi hợp lệ!
        player.removeCard(foundCard);
        discardPile.add(foundCard);
        gameState.setTopCard(foundCard);
        totalTurnsCount++;

        // Xác định màu sắc mới
        if (foundCard.isWild()) {
            gameState.setActiveColor(chosenColor != null && chosenColor != CardColor.WILD ? chosenColor : CardColor.RED);
        } else {
            gameState.setActiveColor(foundCard.getColor());
        }

        gameState.setLastActionLog(player.getUsername() + " đã đánh lá " + foundCard +
                (foundCard.isWild() ? " (Chọn màu " + gameState.getActiveColor() + ")" : ""));
        logAction(player, MatchAction.PLAY_CARD, foundCard, 0, gameState.getLastActionLog());

        // Kiểm tra hết bài -> Thắng cuộc
        if (player.getCardCount() == 0) {
            handleGameOver(player);
            return true;
        }

        // Xử lý hiệu ứng lá bài đặc biệt
        applyCardEffects(foundCard);

        // Kiểm tra phạt quên hô UNO: Nếu còn 1 lá mà chưa hô UNO -> cho 5 giây để hô, nếu không phạt 2 lá
        if (player.getCardCount() == 1 && !player.isUno()) {
            scheduleUnoPenalty(player.getUserId());
        }

        // Chuyển lượt kế tiếp
        turnNumber++;
        advanceTurn();
        startTurnTimer();
        broadcastGameState();
        serverControl.sendHandUpdate(userId, player.getHand());
        return true;
    }

    private void scheduleUnoPenalty(int userId) {
        timerExecutor.schedule(() -> {
            synchronized (GameManager.this) {
                if (gameState == null || gameState.isGameOver()) {
                    return;
                }
                Player p = room.getPlayer(userId);
                // Nếu 5 giây trôi qua mà vẫn có 1 lá và CHƯA hô UNO thì phạt!
                if (p != null && p.getCardCount() == 1 && !p.isUno()) {
                    Card c1 = drawCardFromDeck();
                    Card c2 = drawCardFromDeck();
                    if (c1 != null) p.addCard(c1);
                    if (c2 != null) p.addCard(c2);

                    gameState.setLastActionLog("HỆ THỐNG: " + p.getUsername() + " quên hô UNO trong 5 giây! Bị phạt bốc 2 lá bài.");
                    logAction(p, MatchAction.UNO_PENALTY, null, 0, gameState.getLastActionLog());
                    serverControl.sendHandUpdate(userId, p.getHand());
                    broadcastGameState();
                }
            }
        }, 5, TimeUnit.SECONDS);
    }

    /**
     * Xử lý yêu cầu bốc bài từ người chơi.
     */
    public synchronized void handleDrawCard(int userId) {
        drawCardForTurn(userId, false);
    }

    /**
     * Bốc 1 lá cho người đang tới lượt rồi chuyển lượt.
     * @param byTimeout true nếu do hết 15 giây (hệ thống tự bốc), false nếu người chơi chủ động bốc
     */
    private synchronized void drawCardForTurn(int userId, boolean byTimeout) {
        Player player = room.getPlayer(userId);
        if (player == null || player.getSeatNumber() != gameState.getCurrentTurnSeat()) {
            return;
        }

        Card newCard = drawCardFromDeck();
        if (newCard != null) {
            player.addCard(newCard);
            if (player.getCardCount() > 1) {
                player.setUno(false); // Hủy trạng thái UNO nếu bài > 1
            }
            gameState.setLastActionLog(player.getUsername() + " đã bốc 1 lá bài.");
            serverControl.sendHandUpdate(userId, player.getHand());
            logAction(player, byTimeout ? MatchAction.TIMEOUT_DRAW : MatchAction.DRAW_CARD, null, 0,
                    byTimeout ? "Hết 15 giây! " + player.getUsername() + " bị hệ thống tự động bốc 1 lá bài."
                              : player.getUsername() + " chủ động bốc 1 lá bài.");
        }

        turnNumber++;
        advanceTurn();
        startTurnTimer();
        broadcastGameState();
    }

    /**
     * Hô UNO khi còn 2 lá chuẩn bị đánh, hoặc còn 1 lá.
     */
    public synchronized void handleCallUno(int userId) {
        Player player = room.getPlayer(userId);
        if (player != null && player.getCardCount() <= 2) {
            player.setUno(true);
            gameState.setLastActionLog(player.getUsername() + " đã hô: 'UNO!!!'");
            logAction(player, MatchAction.CALL_UNO, null, 0, gameState.getLastActionLog());
            broadcastGameState();
        }
    }

    private void applyCardEffects(Card card) {
        int numPlayers = room.getCurrentPlayerCount();
        if (card.getValue() == CardValue.REVERSE) {
            if (numPlayers == 2) {
                // Với 2 người, Reverse hoạt động như Skip
                gameState.setCurrentTurnSeat(getNextSeat(gameState.getCurrentTurnSeat()));
            } else {
                gameState.setDirection(gameState.getDirection() * -1);
            }
        } else if (card.getValue() == CardValue.SKIP) {
            // Bỏ qua lượt người tiếp theo
            gameState.setCurrentTurnSeat(getNextSeat(gameState.getCurrentTurnSeat()));
        } else if (card.getValue() == CardValue.DRAW_TWO) {
            // Người tiếp theo bị bốc 2 lá và mất lượt
            int nextSeat = getNextSeat(gameState.getCurrentTurnSeat());
            Player nextPlayer = room.getPlayerBySeat(nextSeat);
            if (nextPlayer != null) {
                nextPlayer.addCard(drawCardFromDeck());
                nextPlayer.addCard(drawCardFromDeck());
                serverControl.sendHandUpdate(nextPlayer.getUserId(), nextPlayer.getHand());
                logAction(nextPlayer, MatchAction.DRAW_PENALTY, card, 0,
                        nextPlayer.getUsername() + " bị +2: bốc 2 lá và mất lượt");
            }
            gameState.setCurrentTurnSeat(nextSeat);
        } else if (card.getValue() == CardValue.WILD_DRAW_FOUR) {
            // Người tiếp theo bị bốc 4 lá và mất lượt
            int nextSeat = getNextSeat(gameState.getCurrentTurnSeat());
            Player nextPlayer = room.getPlayerBySeat(nextSeat);
            if (nextPlayer != null) {
                for (int i = 0; i < 4; i++) {
                    nextPlayer.addCard(drawCardFromDeck());
                }
                serverControl.sendHandUpdate(nextPlayer.getUserId(), nextPlayer.getHand());
                logAction(nextPlayer, MatchAction.DRAW_PENALTY, card, 0,
                        nextPlayer.getUsername() + " bị +4: bốc 4 lá và mất lượt");
            }
            gameState.setCurrentTurnSeat(nextSeat);
        }
    }

    private int getNextSeat(int currentSeat) {
        int num = room.getCurrentPlayerCount();
        int next = (currentSeat + gameState.getDirection()) % num;
        if (next < 0) next += num;
        return next;
    }

    private void advanceTurn() {
        gameState.setCurrentTurnSeat(getNextSeat(gameState.getCurrentTurnSeat()));
    }

    /**
     * Bắt đầu đếm ngược 15 giây cho lượt đi hiện tại.
     */
    private synchronized void startTurnTimer() {
        if (timerTask != null && !timerTask.isDone()) {
            timerTask.cancel(true);
        }
        gameState.setRemainingSeconds(15);

        timerTask = timerExecutor.scheduleAtFixedRate(new Runnable() {
            @Override
            public void run() {
                synchronized (GameManager.this) {
                    if (gameState.isGameOver()) {
                        timerTask.cancel(true);
                        return;
                    }
                    int rem = gameState.getRemainingSeconds() - 1;
                    gameState.setRemainingSeconds(rem);

                    if (rem <= 0) {
                        timerTask.cancel(true);
                        // Hết 15 giây: Server tự động cho người chơi bốc bài và chuyển lượt
                        Player currentPlayer = room.getPlayerBySeat(gameState.getCurrentTurnSeat());
                        if (currentPlayer != null) {
                            gameState.setLastActionLog("Hết 15s! " + currentPlayer.getUsername() + " bị tự động bốc bài.");
                            drawCardForTurn(currentPlayer.getUserId(), true);
                        }
                    }
                }
            }
        }, 1, 1, TimeUnit.SECONDS);
    }

    /**
     * Xử lý người chơi mất kết nối / thoát trận giữa chừng:
     * Luật game không dùng Bot đánh thay. Người còn lại sẽ được xử thắng ngay lập tức.
     */
    public synchronized void handlePlayerDisconnect(int userId) {
        if (gameState == null || gameState.isGameOver()) {
            return;
        }

        Player disconnectedPlayer = room.getPlayer(userId);
        if (disconnectedPlayer == null) {
            return;
        }

        // Tìm người chơi đối thủ còn lại trong phòng
        Player remainingWinner = null;
        for (Player p : room.getPlayers()) {
            if (p.getUserId() != userId) {
                remainingWinner = p;
                break;
            }
        }

        if (remainingWinner != null) {
            String log = disconnectedPlayer.getUsername() + " đã ngắt kết nối/thoát trận! " 
                    + remainingWinner.getUsername() + " giành chiến thắng!";
            logAction(disconnectedPlayer, MatchAction.LEAVE_GAME, null, 0,
                    disconnectedPlayer.getUsername() + " thoát trận / mất kết nối");
            handleGameOver(remainingWinner, log);

            // Sau khi ván kết thúc, xóa người chơi đã thoát khỏi phòng
            room.removePlayer(userId);
            // Chuyển chủ phòng cho người còn lại nếu người thoát là chủ phòng
            if (room.getHostId() == userId) {
                room.setHostId(remainingWinner.getUserId());
                room.setHostName(remainingWinner.getUsername());
            }
            serverControl.broadcastRoomList();
        } else {
            stopGame();
        }
    }

    public synchronized void stopGame() {
        if (timerTask != null && !timerTask.isDone()) {
            timerTask.cancel(true);
        }
    }

    /**
     * Kết thúc ván chơi: Tính điểm và ghi nhận CSDL.
     */
    private void handleGameOver(Player winner) {
        handleGameOver(winner, "VÁN ĐẤU KẾT THÚC! NGƯỜI CHIẾN THẮNG: " + winner.getUsername());
    }

    /**
     * Kết thúc ván chơi kèm thông báo nguyên nhân cụ thể.
     */
    private void handleGameOver(Player winner, String actionLog) {
        if (timerTask != null) timerTask.cancel(true);

        gameState.setGameOver(true);
        gameState.setWinnerUsername(winner.getUsername());
        if (actionLog != null && !actionLog.isEmpty()) {
            gameState.setLastActionLog(actionLog);
        } else {
            gameState.setLastActionLog("VÁN ĐẤU KẾT THÚC! NGƯỜI CHIẾN THẮNG: " + winner.getUsername());
        }

        // Tính điểm: Người thắng được +20 điểm, người thua bị -20 điểm
        Map<Integer, Integer> scoreChanges = new HashMap<Integer, Integer>();
        scoreChanges.put(winner.getUserId(), 20);
        userDAO.updateStats(winner.getUserId(), 20, true);
        logAction(winner, MatchAction.WIN, null, 20, gameState.getLastActionLog());
        ClientHandler winnerHandler = serverControl.getClientById(winner.getUserId());
        if (winnerHandler != null && winnerHandler.getCurrentUser() != null) {
            User wu = winnerHandler.getCurrentUser();
            wu.setScore(wu.getScore() + 20);
            wu.setWinMatches(wu.getWinMatches() + 1);
            wu.setTotalMatches(wu.getTotalMatches() + 1);
        }

        for (Player p : room.getPlayers()) {
            if (p.getUserId() != winner.getUserId()) {
                scoreChanges.put(p.getUserId(), -20);
                userDAO.updateStats(p.getUserId(), -20, false);
                logAction(p, MatchAction.LOSE, null, -20,
                        p.getUsername() + " thua ván, còn " + p.getCardCount() + " lá trên tay");
                ClientHandler loserHandler = serverControl.getClientById(p.getUserId());
                if (loserHandler != null && loserHandler.getCurrentUser() != null) {
                    User lu = loserHandler.getCurrentUser();
                    lu.setScore(Math.max(0, lu.getScore() - 20));
                    lu.setTotalMatches(lu.getTotalMatches() + 1);
                }
            }
        }

        // Lưu vào CSDL qua MatchDAO: tổng quan ván (match), người tham gia (match_player), nhật ký hành động (match_action)
        int matchId = matchDAO.saveMatchResult(room.getName(), winner.getUserId(), totalTurnsCount, room.getPlayers(), scoreChanges);
        if (matchId > 0) {
            matchDAO.saveMatchActions(matchId, this.actionLog);
        }

        // Phát sóng trạng thái bàn cờ (Game Over) đến người chơi trước khi cập nhật phòng
        broadcastGameState();

        room.setStatus(Room.STATUS_FINISHED);
        serverControl.getRoomManager().removeGameManager(room.getId());
        // Xóa bot nếu có
        room.getPlayers().removeIf(Player::isBot);
        if (room.getCurrentPlayerCount() > 0 && room.getPlayer(room.getHostId()) == null) {
            Player newHost = room.getPlayers().get(0);
            room.setHostId(newHost.getUserId());
            room.setHostName(newHost.getUsername());
        }
        serverControl.updateRoomUsersStatus(room.getId(), "Đang trong phòng");
        serverControl.broadcastRoomList();
        serverControl.broadcastOnlineUsers();
    }

    /**
     * Gửi trạng thái bàn cờ hiện tại tới tất cả người chơi trong phòng.
     */
    private void broadcastGameState() {
        gameState.setDrawPileCount(drawPile != null ? drawPile.size() : 0);

        List<GameState.PlayerSummary> summaries = new ArrayList<GameState.PlayerSummary>();
        for (Player p : room.getPlayers()) {
            summaries.add(new GameState.PlayerSummary(
                    p.getUserId(), p.getUsername(), p.getSeatNumber(),
                    p.getCardCount(), p.isUno(), p.isBot()
            ));
        }
        gameState.setPlayerSummaries(summaries);

        serverControl.broadcastToRoom(room.getId(), gameState);
    }

    /**
     * Ghi 1 hành động vào nhật ký ván đấu (gọi bên trong các phương thức synchronized của GameManager).
     */
    private void logAction(Player p, String actionType, Card card, int scoreImpact, String description) {
        if (p == null) {
            return;
        }
        String cardText = (card != null) ? card.getColor() + " " + card.getValue() : null;
        actionLog.add(new MatchAction(p.getUserId(), turnNumber, actionType, cardText,
                p.getCardCount(), scoreImpact, description));
    }

    public GameState getGameState() {
        return gameState;
    }
}
