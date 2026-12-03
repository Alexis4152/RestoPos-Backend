package com.nexora.restopos.repository;

import com.nexora.restopos.model.CostoEnvio;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface CostoEnvioRepository extends JpaRepository<CostoEnvio, Long> {

    List<CostoEnvio> findByTiendaIdOrderByIdAsc(Long tiendaId);

    Optional<CostoEnvio> findFirstByTiendaIdAndPredeterminadoTrue(Long tiendaId);

    boolean existsByTiendaId(Long tiendaId);

    boolean existsByTiendaIdAndNombreIgnoreCaseAndIdNot(Long tiendaId, String nombre, Long id);
}
