package com.nexora.restopos.repository;

import com.nexora.restopos.model.ArcoRequest;
import com.nexora.restopos.model.ArcoRequestStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/** Solicitudes ARCO, sin filtro de tienda: son de la plataforma completa. */
public interface ArcoRequestRepository extends JpaRepository<ArcoRequest, Long> {

    /** Todas (o solo las de un estado), las que falta atender primero y luego de la más reciente a la más antigua. */
    @Query("SELECT a FROM ArcoRequest a WHERE (:status IS NULL OR a.status = :status) " +
           "ORDER BY CASE WHEN a.status IN (com.nexora.restopos.model.ArcoRequestStatus.PENDING, " +
           "com.nexora.restopos.model.ArcoRequestStatus.INFO_REQUESTED, " +
           "com.nexora.restopos.model.ArcoRequestStatus.APPROVED) THEN 0 ELSE 1 END, a.createdAt DESC")
    List<ArcoRequest> search(@Param("status") ArcoRequestStatus status);

    /** Cuántas siguen sin cerrar (pendientes, esperando información o por ejecutar): el contador del menú. */
    @Query("SELECT COUNT(a) FROM ArcoRequest a WHERE a.status IN (" +
           "com.nexora.restopos.model.ArcoRequestStatus.PENDING, " +
           "com.nexora.restopos.model.ArcoRequestStatus.INFO_REQUESTED, " +
           "com.nexora.restopos.model.ArcoRequestStatus.APPROVED)")
    long countOpen();

    List<ArcoRequest> findByRequesterUserIdOrderByCreatedAtDesc(Long requesterUserId);

    List<ArcoRequest> findByRequesterClienteIdOrderByCreatedAtDesc(Long requesterClienteId);

    Optional<ArcoRequest> findByTrackingTokenHash(String trackingTokenHash);

    /** Solicitudes esperando información del titular cuyo plazo para responder ya venció. */
    List<ArcoRequest> findByStatusAndInfoDueBefore(ArcoRequestStatus status, LocalDate before);

    /** Purga las solicitudes del formulario público que nunca confirmaron su correo. */
    @Modifying
    @Query("DELETE FROM ArcoRequest a WHERE a.status = :status AND a.createdAt < :before")
    int deleteByStatusAndCreatedAtBefore(@Param("status") ArcoRequestStatus status, @Param("before") LocalDateTime before);
}
