package io.github.iy88.project2.account.kernel;

import java.util.UUID;

public record LockedAccountPair(AccountEntity actor, AccountEntity target) {
    public static LockedAccountPair load(AccountLifecycleRepository accounts, UUID actorId, UUID targetId) {
        if (actorId.toString().compareTo(targetId.toString()) <= 0) {
            return new LockedAccountPair(accounts.requireAccount(actorId, true), accounts.requireAccount(targetId, true));
        }
        AccountEntity target = accounts.requireAccount(targetId, true);
        return new LockedAccountPair(accounts.requireAccount(actorId, true), target);
    }
}
