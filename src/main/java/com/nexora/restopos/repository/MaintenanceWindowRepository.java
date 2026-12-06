package com.nexora.restopos.repository;

import com.nexora.restopos.model.MaintenanceWindow;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDateTime;
import java.util.Optional;

public interface MaintenanceWindowRepository extends JpaRepository<MaintenanceWindow, Long> {

    /** La ventana que importa ahora: la que está en curso o, si no hay, la próxima programada. */
    Optional<MaintenanceWindow> findFirstByEndAtAfterOrderByStartAtAsc(LocalDateTime now);
}
