package com.ptit.uno.model;

import java.io.Serializable;
import java.sql.Timestamp;

/**
 * Thực thể MatchAction ánh xạ bảng `match_action`: lưu vết từng hành động trong ván đấu
 * (chia bài, đánh bài, bốc bài, hô UNO, bị phạt, hết giờ, thắng/thua) để minh bạch điểm số.
 */
public class MatchAction implements Serializable {
    private static final long serialVersionUID = 1L;

    // Các loại hành động được ghi nhận
    public static final String DEAL = "DEAL";                 // Được chia 7 lá đầu ván
    public static final String PLAY_CARD = "PLAY_CARD";       // Đánh 1 lá bài hợp lệ
    public static final String DRAW_CARD = "DRAW_CARD";       // Chủ động bốc 1 lá
    public static final String TIMEOUT_DRAW = "TIMEOUT_DRAW"; // Hết 15 giây, hệ thống tự bốc
    public static final String DRAW_PENALTY = "DRAW_PENALTY"; // Bị +2 / +4 và mất lượt
    public static final String CALL_UNO = "CALL_UNO";         // Hô UNO
    public static final String UNO_PENALTY = "UNO_PENALTY";   // Quên hô UNO, phạt 2 lá
    public static final String LEAVE_GAME = "LEAVE_GAME";     // Thoát trận / mất kết nối
    public static final String WIN = "WIN";                   // Kết thúc ván: thắng
    public static final String LOSE = "LOSE";                 // Kết thúc ván: thua

    private int userId;
    private int turnNumber;
    private String actionType;
    private String cardPlayed;
    private int cardsCountAfter;
    private int scoreImpact;
    private String description;
    private Timestamp createdAt;

    public MatchAction() {
    }

    public MatchAction(int userId, int turnNumber, String actionType, String cardPlayed,
                       int cardsCountAfter, int scoreImpact, String description) {
        this.userId = userId;
        this.turnNumber = turnNumber;
        this.actionType = actionType;
        this.cardPlayed = cardPlayed;
        this.cardsCountAfter = cardsCountAfter;
        this.scoreImpact = scoreImpact;
        this.description = description;
        this.createdAt = new Timestamp(System.currentTimeMillis());
    }

    public int getUserId() {
        return userId;
    }

    public void setUserId(int userId) {
        this.userId = userId;
    }

    public int getTurnNumber() {
        return turnNumber;
    }

    public void setTurnNumber(int turnNumber) {
        this.turnNumber = turnNumber;
    }

    public String getActionType() {
        return actionType;
    }

    public void setActionType(String actionType) {
        this.actionType = actionType;
    }

    public String getCardPlayed() {
        return cardPlayed;
    }

    public void setCardPlayed(String cardPlayed) {
        this.cardPlayed = cardPlayed;
    }

    public int getCardsCountAfter() {
        return cardsCountAfter;
    }

    public void setCardsCountAfter(int cardsCountAfter) {
        this.cardsCountAfter = cardsCountAfter;
    }

    public int getScoreImpact() {
        return scoreImpact;
    }

    public void setScoreImpact(int scoreImpact) {
        this.scoreImpact = scoreImpact;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public Timestamp getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Timestamp createdAt) {
        this.createdAt = createdAt;
    }

    @Override
    public String toString() {
        return "MatchAction{turn=" + turnNumber + ", user=" + userId + ", type=" + actionType
                + ", card=" + cardPlayed + ", cardsAfter=" + cardsCountAfter + "}";
    }
}
