package com.isc.edrak.persona;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface PersonaRepository extends JpaRepository<Persona, UUID> {

    Optional<Persona> findByPublicId(String publicId);

    Optional<Persona> findByCode(String code);
}
