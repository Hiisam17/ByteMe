package org.example.repository;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.example.entity.Food;

@RequiredArgsConstructor
public class FoodInventoryRepositoryImpl implements FoodInventoryRepository {
    private final EntityManager manager;

    @Override
    public Optional<Food> lockById(long id) {
        Food reference = manager.getReference(Food.class, id);
        if (manager.getEntityManagerFactory().getPersistenceUnitUtil().isLoaded(reference)) {
            // A prior plain read may hold an old snapshot. Refresh it under the row lock.
            // An already locked instance can contain pending changes from this transaction.
            if (manager.getLockMode(reference) != LockModeType.PESSIMISTIC_WRITE) {
                manager.refresh(reference, LockModeType.PESSIMISTIC_WRITE);
            }
            return Optional.of(reference);
        }
        return manager.createQuery("select f from Food f where f.id = :id", Food.class)
                .setParameter("id", id)
                .setLockMode(LockModeType.PESSIMISTIC_WRITE)
                .getResultList().stream().findFirst();
    }
}
