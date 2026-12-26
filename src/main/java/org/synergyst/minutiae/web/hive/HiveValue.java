package org.synergyst.minutiae.web.hive;

/**
 * A single named value within a Hive key, analogous to a registry value.
 *
 * <p>{@code name} is the stable technical identifier a client addresses the value by; {@code label} is the localised caption shown in its place. {@code display} is the human-rendered form of the data; {@code raw} is the underlying machine value; {@code link} is the target Hive path when {@link #type()} is {@link ValueType#LINK}, and null otherwise.
 *
 * @param name    technical value name
 * @param label   localised caption, or null to show the name
 * @param type    value type
 * @param display human-rendered form
 * @param raw     underlying machine value
 * @param link    target path for a link value, or null
 */
public record HiveValue(String name, String label, ValueType type, String display, String raw, String link) {

    /** Returns the caption shown for the value: the label when present, otherwise the name. */
    public String caption() {
        return label != null ? label : name;
    }
}