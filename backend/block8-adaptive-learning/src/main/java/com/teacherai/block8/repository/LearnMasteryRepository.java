package com.teacherai.block8.repository;

import com.teacherai.block8.entity.LearnMasteryEntity;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface LearnMasteryRepository extends JpaRepository<LearnMasteryEntity, Long> {

    List<LearnMasteryEntity> findBySessionIdOrderByIdAsc(String sessionId);

    Optional<LearnMasteryEntity> findBySessionIdAndBlockId(String sessionId, String blockId);
}
