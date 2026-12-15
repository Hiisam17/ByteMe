package org.example.repository;

import org.example.dto.FoodStock;
import org.example.entity.Food;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.Collection;
import java.util.List;

public interface FoodRepository extends JpaRepository<Food, Long>, FoodInventoryRepository {
    @Query("""
            select f from Food f
            where f.status = 'ACTIVE' and (:categoryId is null or f.categoryId = :categoryId)
            order by f.id""")
    List<Food> findActive(Long categoryId);

    @Query("""
            select f from Food f
            where f.status = 'ACTIVE' and (:categoryId is null or f.categoryId = :categoryId)
              and (lower(f.name) like lower(concat('%', :keyword, '%')) escape '!'
                   or lower(f.description) like lower(concat('%', :keyword, '%')) escape '!')
            order by f.id""")
    List<Food> searchActive(String keyword, Long categoryId);

    @Query("""
            select new org.example.dto.FoodStock(f.id, f.stockQuantity) from Food f
            where f.status = 'ACTIVE' and f.id in :ids""")
    List<FoodStock> findActiveStockByIds(Collection<Long> ids);

    boolean existsByName(String name);
    boolean existsByNameAndIdNot(String name, Long id);
}
