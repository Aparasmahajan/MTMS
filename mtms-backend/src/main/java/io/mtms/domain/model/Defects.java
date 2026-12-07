package io.mtms.domain.model;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The value lists a defect ticket uses: where it was found and how bad it is.
 *
 * <p>Defects are a type of ticket now (see {@link Tickets}); the old {@code defects} table is no
 * longer read or written and is dropped once its copy has been checked.
 */
public final class Defects {

  private Defects() {}

  public enum Phase {
    STAGING_TEST("Staging test"),
    PREPROD_TEST("Preprod test"),
    PROD_DEPLOYMENT("Prod deployment");

    private final String wire;

    Phase(String wire) {
      this.wire = wire;
    }

    public String wire() {
      return wire;
    }

    public static Phase fromWire(String wire) {
      for (Phase phase : values()) {
        if (phase.wire.equals(wire)) {
          return phase;
        }
      }
      throw new IllegalArgumentException("Unknown defect phase: " + wire);
    }
  }

  public enum Severity {
    HIGH("High"),
    MED("Med"),
    LOW("Low");

    private final String wire;

    Severity(String wire) {
      this.wire = wire;
    }

    public String wire() {
      return wire;
    }

    public static Severity fromWire(String wire) {
      for (Severity severity : values()) {
        if (severity.wire.equalsIgnoreCase(wire == null ? "" : wire.trim())) {
          return severity;
        }
      }
      throw new IllegalArgumentException("Unknown severity: " + wire);
    }
  }
}
