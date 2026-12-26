package org.synergyst.minutiae.engine;

import java.util.Locale;

/**
 * Atomic platform event a rule may bind to.
 *
 * <p>The set is closed and maps directly onto the raw event name that follows the {@code on} keyword in a rule declaration. Recognition is case-insensitive. Each constant corresponds to one entry of the language event catalogue; the upper-cased catalogue name is the constant name.
 */
public enum EventKind {

    /** A chat message. Subject is the speaker. Fields {@code message}, {@code length}. */
    CHAT,

    /** A block break. Subject is the breaker. Field {@code block}. */
    BREAK,

    /** A player connection. Subject is the joining player. Field {@code ip}. */
    LOGIN,

    /** An evasion flag. Subject is the flagged account. Fields {@code score}, {@code banned}. */
    EVASION,

    /** A command invocation. Subject is the invoker. Fields {@code command} (lowercased root without the slash), {@code args}. */
    COMMAND,

    /** A block placement. Subject is the placer. Field {@code block}. */
    PLACE,

    /** A player death. Subject is the deceased. Fields {@code killer} (account text, empty when none), {@code cause}. */
    DEATH,

    /** A player kill. Subject is the killer. Field {@code victim} (account text). */
    KILL,

    /** A player disconnection. Subject is the departing player. No fields. */
    QUIT,

    /** A sign edit. Subject is the editor. Field {@code text}, the lines joined by a newline. */
    SIGN,

    /** An anvil rename preview. Subject is the viewer. Field {@code name}. The platform raises it on every change of the rename text. */
    ANVIL,

    /** A book edit. Subject is the editor. Fields {@code title} (empty when unsigned), {@code pages}. */
    BOOK;

    /**
     * Resolves an event kind from a raw name.
     *
     * @param raw the event name as written after {@code on}
     * @return the kind, or null when unrecognised
     */
    public static EventKind parse(final String raw) {
        if (raw == null) {
            return null;
        }
        return switch (raw.toLowerCase(Locale.ROOT)) {
            case "chat" -> CHAT;
            case "break" -> BREAK;
            case "login" -> LOGIN;
            case "evasion" -> EVASION;
            case "command" -> COMMAND;
            case "place" -> PLACE;
            case "death" -> DEATH;
            case "kill" -> KILL;
            case "quit" -> QUIT;
            case "sign" -> SIGN;
            case "anvil" -> ANVIL;
            case "book" -> BOOK;
            default -> null;
        };
    }
}