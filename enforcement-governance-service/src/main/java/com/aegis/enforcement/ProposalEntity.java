package com.aegis.enforcement;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;

@Entity
@Table(name = "enforcement_proposals")
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ProposalEntity {
    public static final int MAX_REASON_LENGTH = 1000;

    @Id
    private String proposalId;
    private String targetId;   // userId (FREEZE/THROTTLE) or ticker (HALT_TICKER)
    private String actionType; // FREEZE_ACCOUNT, THROTTLE_TRADER, HALT_TICKER
    @Column(length = MAX_REASON_LENGTH)
    private String reason;
    private String status;     // PENDING, APPROVED or LIFTED
    private Instant createdAt;
    private Instant approvedAt;
    private String proposedBy; // audit trail: who filed it, e.g. "secops-agent via mcp-server"
    private String approvedBy; // the compliance officer who approved it
}
