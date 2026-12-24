package com.sepaledger.domain;

public enum TransferStatus {
    PENDING_APPROVAL,
    MANAGER_APPROVED,
    SETTLED,
    REJECTED,
    CANCELLED
}
