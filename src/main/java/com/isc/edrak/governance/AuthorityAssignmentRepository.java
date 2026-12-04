package com.isc.edrak.governance;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AuthorityAssignmentRepository extends JpaRepository<AuthorityAssignment, UUID> {

    Optional<AuthorityAssignment> findByPublicId(String publicId);

    /**
     * Grants in force for one function on a date.
     *
     * <p>Filtered in the query rather than in memory: this runs on the path of
     * every confirmation, and reading a whole authority table to discard most
     * of it would put the governance check on the wrong side of the section 25
     * latency budget as the table grows.
     */
    @Query("""
            select a from AuthorityAssignment a
            where a.functionCode = :function
              and a.revokedAt is null
              and a.effectiveFrom <= :on
              and (a.effectiveTo is null or a.effectiveTo >= :on)
            """)
    List<AuthorityAssignment> liveFor(@Param("function") String functionCode,
                                      @Param("on") LocalDate on);

    @Query("""
            select a from AuthorityAssignment a
            where a.revokedAt is null
              and a.effectiveFrom <= :on
              and (a.effectiveTo is null or a.effectiveTo >= :on)
            order by a.functionCode, a.domainCode
            """)
    List<AuthorityAssignment> allLive(@Param("on") LocalDate on);

    /**
     * Every live grant this function holds over this domain — a list, not an
     * optional, since 3 October.
     *
     * <p>It returned {@code Optional} while CONFIRM was the only kind of
     * authority there was, and one grant per function and domain was therefore
     * the whole truth. A function may now both owe answers about a domain and
     * be the one who confirms them — two separate acts a human took for two
     * separate reasons — so this query can legitimately match two rows, and an
     * {@code Optional} would have thrown on exactly the pairing the SUPPLY kind
     * exists to create.
     */
    @Query("""
            select a from AuthorityAssignment a
            where a.functionCode = :function and a.domainCode = :domain
              and a.revokedAt is null
            """)
    List<AuthorityAssignment> liveGrants(@Param("function") String functionCode,
                                         @Param("domain") String domainCode);

    List<AuthorityAssignment> findByFunctionCodeOrderByGrantedAtDesc(String functionCode);
}
