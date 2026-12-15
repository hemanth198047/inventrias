package com.abhis.retail.core.catalogue;

import java.util.Set;

/** Product lifecycle. Archive only from DRAFT/DISCONTINUED and never a delete; stock/open-document guard added with the inventory ledger. */
public enum LifecycleState {
    DRAFT, ACTIVE, DISCONTINUED, ARCHIVED;
    public Set<LifecycleState> allowedNext() {
        return switch (this) {
            case DRAFT -> Set.of(ACTIVE, ARCHIVED);
            case ACTIVE -> Set.of(DISCONTINUED);
            case DISCONTINUED -> Set.of(ACTIVE, ARCHIVED);
            case ARCHIVED -> Set.of();
        };
    }
    public boolean canTransitionTo(LifecycleState next) { return allowedNext().contains(next); }
    public boolean isTransactable() { return this == ACTIVE; }
}
