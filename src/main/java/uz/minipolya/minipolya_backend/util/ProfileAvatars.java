package uz.minipolya.minipolya_backend.util;

import java.util.Set;

/**
 * The profile pictures a user can pick in the Mini App. The images ship with the Mini App
 * ({@code src/miniapp/profile/avatars/}); only the id is stored, in {@code users.avatar}.
 * Adding one means adding its image there and its id here; removing one also needs a changeset
 * that clears it from {@code users.avatar}.
 */
public final class ProfileAvatars {

    public static final Set<String> IDS = Set.of(
            "ball", "boot", "gloves", "trophy",
            "jersey", "whistle", "goal", "floodlight",
            "medal", "armband", "armband-amber", "ball-fire");

    private ProfileAvatars() {
    }

    public static boolean isKnown(String id) {
        return id != null && IDS.contains(id);
    }
}
