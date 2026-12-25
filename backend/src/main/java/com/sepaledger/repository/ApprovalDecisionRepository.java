package com.sepaledger.repository;

import com.sepaledger.domain.ApprovalDecision;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ApprovalDecisionRepository extends JpaRepository<ApprovalDecision, UUID> {

    List<ApprovalDecision> findAllByTransferRequestIdOrderByDecidedAtAsc(UUID transferRequestId);
}
