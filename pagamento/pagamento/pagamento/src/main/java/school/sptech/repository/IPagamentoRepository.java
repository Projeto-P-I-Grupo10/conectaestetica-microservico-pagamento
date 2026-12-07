package school.sptech.repository;


import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;
import school.sptech.model.Pagamento;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.Optional;

public interface IPagamentoRepository extends JpaRepository<Pagamento,Long> {
    boolean existsByIdUsuarioAndIdTurmaAndStatusAndDataExpiracaoAfter(
            Long idUsuario, Long idTurma, String status, LocalDateTime agora);

    boolean existsByIdUsuarioAndIdTurmaAndStatusIgnoreCase(Long idUsuario, Long idTurma, String status);

    // Pode existir mais de um pagamento para o mesmo (curso, usuário) ao longo do
    // tempo (ex.: um PIX anterior expirou/cancelou e outro foi criado). Retorna o
    // mais recente (maior id) para evitar NonUniqueResultException.
    Optional<Pagamento> findFirstByIdTurmaAndIdUsuarioOrderByIdDesc(Long idTurma, Long idUsuario);

    // Atualiza só o status e só se o status atual não for final. Evita que uma consulta
    // ao Mercado Pago iniciada antes do webhook sobrescreva o "APPROVED" gravado por ele.
    @Modifying
    @Transactional
    @Query("""
            UPDATE Pagamento p
               SET p.status = :status
             WHERE p.id = :id
               AND (p.status IS NULL OR LOWER(p.status) NOT IN :statusFinais)
            """)
    int atualizarStatusSeNaoFinal(@Param("id") Long id,
                                  @Param("status") String status,
                                  @Param("statusFinais") Collection<String> statusFinais);

}
