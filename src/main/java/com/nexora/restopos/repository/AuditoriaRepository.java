package com.nexora.restopos.repository;

import com.nexora.restopos.model.Auditoria;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AuditoriaRepository extends JpaRepository<Auditoria, Long> {

    @Query("SELECT a FROM Auditoria a WHERE (:tiendaId IS NULL OR a.tienda.id = :tiendaId) ORDER BY a.createdAt DESC")
    Page<Auditoria> search(@Param("tiendaId") Long tiendaId, Pageable pageable);

    @Query("SELECT a FROM Auditoria a LEFT JOIN a.usuario u WHERE (:tiendaId IS NULL OR a.tienda.id = :tiendaId) " +
            "AND a.createdAt >= :desde AND a.createdAt < :hasta " +
            "AND (:usuarioId = 0 OR u.id = :usuarioId) " +
            "AND (:accion = '' OR a.accion = :accion) " +
            "AND (:q = '' OR lower(a.accion) LIKE :q OR lower(a.entidad) LIKE :q OR lower(coalesce(a.motivo, '')) LIKE :q " +
            "  OR lower(coalesce(a.valorAnterior, '')) LIKE :q OR lower(coalesce(a.valorNuevo, '')) LIKE :q " +
            "  OR lower(coalesce(u.name, '')) LIKE :q) " +
            "ORDER BY a.createdAt DESC, a.id DESC")
    Page<Auditoria> buscar(@Param("tiendaId") Long tiendaId, @Param("desde") java.time.LocalDateTime desde,
                           @Param("hasta") java.time.LocalDateTime hasta, @Param("usuarioId") Long usuarioId,
                           @Param("accion") String accion, @Param("q") String q, Pageable pageable);

    @Query("SELECT DISTINCT a.accion FROM Auditoria a WHERE (:tiendaId IS NULL OR a.tienda.id = :tiendaId) ORDER BY a.accion")
    java.util.List<String> acciones(@Param("tiendaId") Long tiendaId);

    @Query("SELECT DISTINCT u.id, u.name FROM Auditoria a JOIN a.usuario u WHERE (:tiendaId IS NULL OR a.tienda.id = :tiendaId) ORDER BY u.name")
    java.util.List<Object[]> usuarios(@Param("tiendaId") Long tiendaId);
}
