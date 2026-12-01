package com.shiftwork.database.repository;

/**
 * Marker interface for all Shiftwork persistence repository contracts.
 * <p>
 * Feature services must only invoke named operations on their owning repository contract
 * and must never depend on jOOQ, JDBC, or SQL implementations directly.
 */
public interface ShiftworkRepository {
}
