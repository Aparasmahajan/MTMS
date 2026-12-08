package io.mtms.application;

import io.mtms.application.port.AccessRepository;

/**
 * What a person's name may be. One set of rules for every way a name gets in: inviting, the
 * platform console, an administrator's rename and renaming yourself.
 *
 * <p>Names are unique across accounts. That is what lets a name on a record — an audit line, a
 * tick, a sign-off — be rewritten when its owner is renamed without touching somebody else's.
 */
public final class PersonNames {

  public static final int MAX_LENGTH = 120;

  private PersonNames() {}

  /** Trimmed, inner whitespace collapsed, and refused if blank, too long or an email address. */
  public static String clean(String raw) {
    String name = raw == null ? "" : raw.trim().replaceAll("\\s+", " ");
    if (name.isEmpty()) {
      throw ServiceException.validation("Enter the person's name.");
    }
    if (name.length() > MAX_LENGTH) {
      throw ServiceException.validation("A name is at most " + MAX_LENGTH + " characters.");
    }
    if (name.contains("@")) {
      throw ServiceException.validation(
          "Use the person's name, not an email address. The email is asked for separately.");
    }
    return name;
  }

  /** Refuses a name another account already uses. {@code ownEmail} may keep its own. */
  public static void requireFree(AccessRepository access, String name, String ownEmail) {
    access
        .emailOfAccountNamed(name)
        .filter(email -> ownEmail == null || !email.equalsIgnoreCase(ownEmail.trim()))
        .ifPresent(
            email -> {
              throw ServiceException.conflict(
                  "Somebody else is already called “"
                      + name
                      + "”. Add a surname or an initial to tell them apart.");
            });
  }

  /** The way every email is kept: trimmed and lower-cased. */
  public static String email(String raw) {
    return raw == null ? "" : raw.trim().toLowerCase(java.util.Locale.ROOT);
  }
}
