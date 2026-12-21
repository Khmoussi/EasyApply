package com.example.EasyApply.campaign;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "campaign_attachments")
public class CampaignAttachment {

    @Id
    @Column(name = "campaign_id")
    private Long campaignId;

    @Column(nullable = false, length = 255)
    private String filename;

    @Column(name = "content_type", nullable = false, length = 100)
    private String contentType;

    @Column(nullable = false)
    private byte[] content;

    protected CampaignAttachment() {
    }

    public CampaignAttachment(Long campaignId, String filename, String contentType, byte[] content) {
        this.campaignId = campaignId;
        this.filename = filename;
        this.contentType = contentType;
        this.content = content;
    }

    public Long getCampaignId() {
        return campaignId;
    }

    public String getFilename() {
        return filename;
    }

    public String getContentType() {
        return contentType;
    }

    public byte[] getContent() {
        return content;
    }
}
