package com.nexora.restopos.repository;

import com.nexora.restopos.model.CashDayReport;
import com.nexora.restopos.model.CashDayReportStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface CashDayReportRepository extends JpaRepository<CashDayReport, Long> {

    /** Con bloqueo: el envío inicial, el reintento y un reenvío manual nunca corren a la vez. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT r FROM CashDayReport r WHERE r.id = :id")
    Optional<CashDayReport> findByIdForUpdate(@Param("id") Long id);

    List<CashDayReport> findByStatusOrderByIdAsc(CashDayReportStatus status);
}
