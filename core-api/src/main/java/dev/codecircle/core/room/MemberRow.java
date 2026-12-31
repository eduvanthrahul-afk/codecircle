package dev.codecircle.core.room;

import java.util.UUID;

/** A room member with the names the room view shows. handle is null without a linked Codeforces account. */
public record MemberRow(UUID userId, String username, String handle) {}
