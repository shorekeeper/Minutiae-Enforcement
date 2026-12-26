package org.synergyst.minutiae.storage;

/**
 * Role of a party of an appeal.
 *
 * <p>The constant name is the stored code of the role.
 */
public enum PartyRole {

    /** The account the contested sanction is imposed on. Only the claims of this party count toward the appeal limits. */
    SUBJECT,

    /** A staff member who opened the case or entered a pending one. */
    STAFF
}