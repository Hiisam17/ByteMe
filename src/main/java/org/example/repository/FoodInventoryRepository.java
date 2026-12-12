package org.example.repository;

import java.util.Optional;
import org.example.entity.Food;

public interface FoodInventoryRepository {
    Optional<Food> lockById(long id);
}
