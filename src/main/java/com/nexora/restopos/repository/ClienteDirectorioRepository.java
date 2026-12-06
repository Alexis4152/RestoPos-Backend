package com.nexora.restopos.repository;

import com.nexora.restopos.model.ClienteDirectorio;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface ClienteDirectorioRepository extends JpaRepository<ClienteDirectorio, Long> {

    Optional<ClienteDirectorio> findByTiendaIdAndTelefonoClave(Long tiendaId, String telefonoClave);

    /**
     * Clientes de la tienda cuyo teléfono contiene {@code digitos} o cuyo nombre contiene
     * {@code nombre} (en minúsculas); '' = no buscar por ese. Los que pidieron más reciente primero.
     */
    @Query("SELECT c FROM ClienteDirectorio c WHERE c.tienda.id = :tiendaId AND " +
            "((:digitos <> '' AND c.telefonoClave LIKE CONCAT('%', :digitos, '%')) " +
            " OR (:nombre <> '' AND LOWER(c.nombre) LIKE CONCAT('%', :nombre, '%'))) " +
            "ORDER BY c.ultimoPedidoAt DESC NULLS LAST, c.id DESC")
    List<ClienteDirectorio> buscar(@Param("tiendaId") Long tiendaId, @Param("digitos") String digitos,
                                   @Param("nombre") String nombre, Pageable pageable);

    /** Fichas con ese teléfono en todos los restaurantes (solicitudes ARCO). */
    List<ClienteDirectorio> findByTelefonoClave(String telefonoClave);
}
