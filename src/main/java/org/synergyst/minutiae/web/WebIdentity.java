package org.synergyst.minutiae.web;

/**
 * The identity behind a panel session token.
 *
 * <p>A token maps to a named operator and a role. The name is the attribution
 * recorded against every action the session performs, so a panel action is
 * attributable to a person rather than to a permission class; the role bounds
 * what the session may do.
 *
 * @param name the operator name recorded in the audit trail
 * @param role the role name governing capability
 */
public record WebIdentity(String name, String role) {

    /** Reports whether the identity may perform actions. */
    public boolean canWrite() {
        return role.equals("write");
    }
}