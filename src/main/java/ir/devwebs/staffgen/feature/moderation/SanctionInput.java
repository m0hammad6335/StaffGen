package ir.devwebs.staffgen.feature.moderation;

import ir.devwebs.staffgen.command.CommandInput;

import java.util.ArrayList;
import java.util.Locale;
import java.util.Set;

/** Separate sanction arguments from the original visibility switches. */
record SanctionInput(String selector, String reason, String mode) {
    /** Extract preset or duration, preserving multi-word custom reasons. */
    static SanctionInput read(CommandInput command, String defaultMode) {
        var words = new ArrayList<String>();
        String mode = defaultMode;
        for (int i = 2; i < command.words().length; i++) {
            String word = command.words()[i];
            switch (word.toLowerCase(Locale.ROOT)) {
                case "public", "-p" -> mode = "public";
                case "silent", "-s" -> mode = "silent";
                default -> words.add(word);
            }
        }
        if (words.isEmpty()) throw new IllegalArgumentException("usage");
        String selector = words.remove(0);
        String reason = words.isEmpty() ? "" : validate(String.join(" ", words));
        return new SanctionInput(selector, reason, mode);
    }

    /** Accept text from commands and prompts with the same length and control checks. */
    static String validate(String reason) {
        if (reason.isBlank()
                || reason.length() > 2048
                || reason.indexOf('§') >= 0
                || reason.chars().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("invalid-text");
        return reason;
    }

    /** Warn and kick accept free text, using their custom preset. */
    boolean allowsCustomText(String action) {
        return !selector.startsWith("@") && Set.of("warn", "kick").contains(action);
    }
}
