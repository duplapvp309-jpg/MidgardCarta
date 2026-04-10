package com.exemplo.correio;

import java.util.UUID;

public class Letter {
    private final UUID id;
    private final UUID senderUUID;
    private final String senderName;
    private final String content;
    private final long timestamp;
    private boolean read;

    public Letter(UUID id, UUID senderUUID, String senderName, String content, long timestamp, boolean read) {
        this.id = id;
        this.senderUUID = senderUUID;
        this.senderName = senderName;
        this.content = content;
        this.timestamp = timestamp;
        this.read = read;
    }

    public UUID getId() { return id; }
    public UUID getSenderUUID() { return senderUUID; }
    public String getSenderName() { return senderName; }
    public String getContent() { return content; }
    public long getTimestamp() { return timestamp; }
    public boolean isRead() { return read; }
    public void setRead(boolean read) { this.read = read; }
}
