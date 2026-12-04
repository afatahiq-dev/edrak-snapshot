package com.isc.edrak.governance;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.UUID;

public interface ValidationRecordRepository extends JpaRepository<ValidationRecord, UUID> {

    /**
     * The decisions taken on one object, of one kind.
     *
     * <p>{@code canonical_object_id} is a bare UUID rather than a foreign key —
     * it has to be, because it points at eight different tables — so an
     * unqualified lookup is only correct while no two objects anywhere share an
     * id. That is an assumption about luck, and it stopped being true the day a
     * seeded domain version was given the same UUID as a seeded assembly
     * version: the domain's history showed an approval taken on the assembly,
     * by a different function, eight months earlier.
     *
     * <p>Every record is already typed. Reading them without the type was the
     * defect. The untyped finder that used to sit beside this one is deliberately
     * gone rather than deprecated: Spring Data derives a query from any method
     * name that parses, so an untyped lookup can be reintroduced by typing its
     * name, and only its absence from the interface makes that visible in review.
     */
    List<ValidationRecord> findByCanonicalObjectIdAndObjectTypeOrderByDecidedAtAsc(
            UUID canonicalObjectId, String objectType);
}
