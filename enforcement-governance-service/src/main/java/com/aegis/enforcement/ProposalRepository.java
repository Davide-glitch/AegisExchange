package com.aegis.enforcement;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface ProposalRepository extends JpaRepository<ProposalEntity, String> {
    Optional<ProposalEntity> findFirstByTargetIdAndActionTypeOrderByCreatedAtDesc(String targetId, String actionType);

    List<ProposalEntity> findAllByOrderByCreatedAtDesc();
}
