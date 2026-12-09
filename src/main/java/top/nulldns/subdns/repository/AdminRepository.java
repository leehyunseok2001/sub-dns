package top.nulldns.subdns.repository;

import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import top.nulldns.subdns.entity.Admin;

import java.util.List;

public interface AdminRepository extends JpaRepository<Admin, Long> {

    @Override
    @EntityGraph(attributePaths = {"user"})
    List<Admin> findAll();

    boolean existsByUserId(Long userId);

    void deleteByUserId(Long userId);
}
