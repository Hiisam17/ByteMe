package org.example.service;

import lombok.RequiredArgsConstructor;
import org.example.common.BusinessException;
import org.example.dto.FoodDto;
import org.example.dto.FoodRequest;
import org.example.dto.FoodStock;
import org.example.entity.Food;
import org.example.repository.CategoryRepository;
import org.example.repository.FoodRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class FoodService {

    private static final String ACTIVE = "ACTIVE";

    private final FoodRepository foodRepository;
    private final CategoryRepository categoryRepository;
    private final FoodMenuCache menuCache = new FoodMenuCache();

    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public List<FoodDto> getActiveFoods(Long categoryId) {
        return getMenu(categoryId, null);
    }

    @Transactional(readOnly = true)
    public FoodDto getFoodById(Long id) {
        Food food = findFood(id);
        if (!ACTIVE.equals(food.getStatus())) {
            throw foodNotFound();
        }
        return FoodDto.fromEntity(food);
    }

    @Transactional(readOnly = true, propagation = Propagation.REQUIRES_NEW)
    public List<FoodDto> searchFoods(String keyword, Long categoryId) {
        if (keyword == null || keyword.trim().isEmpty() || keyword.trim().length() > 100) {
            throw BusinessException.invalid("VALIDATION_ERROR", "Từ khóa phải có từ 1 đến 100 ký tự.");
        }

        return getMenu(categoryId, escapeLike(keyword.trim()));
    }

    private List<FoodDto> getMenu(Long categoryId, String keyword) {
        // Capture the cache generation before opening the database read snapshot.
        FoodMenuCache.Lookup lookup = menuCache.lookup(categoryId, keyword);
        if (categoryId != null) requireCategory(categoryId);

        List<FoodMenuCache.Item> cached = menuCache.get(lookup);
        if (cached == null) return loadMenu(lookup);
        if (cached.isEmpty()) return List.of();

        List<Long> ids = cached.stream().map(FoodMenuCache.Item::id).toList();
        Map<Long, Integer> stock = foodRepository.findActiveStockByIds(ids).stream()
                .collect(Collectors.toMap(FoodStock::id, FoodStock::stockQuantity));
        if (!menuCache.isCurrent(lookup)) return loadMenu(lookup);
        return cached.stream().filter(item -> stock.containsKey(item.id()))
                .map(item -> item.withStock(stock.get(item.id()))).toList();
    }

    private List<FoodDto> loadMenu(FoodMenuCache.Lookup lookup) {
        FoodMenuCache.Query query = lookup.query();
        List<Food> rows = query.keyword() == null ? foodRepository.findActive(query.categoryId())
                : foodRepository.searchActive(query.keyword(), query.categoryId());
        List<FoodDto> foods = rows.stream().map(FoodDto::fromEntity).toList();
        menuCache.put(lookup, foods);
        return foods;
    }

    @Transactional
    public FoodDto createFood(FoodRequest request) {
        requireCategory(request.categoryId());

        String name = request.name().trim();
        if (foodRepository.existsByName(name)) {
            throw duplicateName();
        }

        Food food = Food.builder()
                .categoryId(request.categoryId())
                .name(name)
                .description(request.description())
                .price(request.price())
                .imageUrl(request.imageUrl())
                .stockQuantity(request.stockQuantity() != null ? request.stockQuantity() : 0)
                .status(request.status() != null ? request.status() : ACTIVE)
                .build();
        FoodDto created = FoodDto.fromEntity(foodRepository.save(food));
        menuCache.invalidateAfterCommit();
        return created;
    }

    @Transactional
    public FoodDto updateFood(Long id, FoodRequest request) {
        Food food = lockFood(id);
        requireCategory(request.categoryId());

        String name = request.name().trim();
        if (foodRepository.existsByNameAndIdNot(name, id)) {
            throw duplicateName();
        }

        food.setCategoryId(request.categoryId());
        food.setName(name);
        food.setDescription(request.description());
        food.setPrice(request.price());
        food.setImageUrl(request.imageUrl());
        if (request.stockQuantity() != null) food.setStockQuantity(request.stockQuantity());
        if (request.status() != null) food.setStatus(request.status());
        menuCache.invalidateAfterCommit();
        return FoodDto.fromEntity(food);
    }

    @Transactional
    public void deleteFood(Long id) {
        lockFood(id).setStatus("INACTIVE");
        menuCache.invalidateAfterCommit();
    }


    @Transactional(readOnly = true)
    public FoodDto getAvailableFood(long id) {
        Food food = findFood(id);
        requireActive(food);
        return FoodDto.fromEntity(food);
    }

    @Transactional(readOnly = true)
    public Map<Long, FoodDto> findByIds(Collection<Long> ids) {
        return foodRepository.findAllById(ids).stream()
                .map(FoodDto::fromEntity)
                .collect(Collectors.toMap(FoodDto::id, Function.identity()));
    }


    @Transactional(propagation = Propagation.MANDATORY)
    public void lockStockRows(Collection<Long> ids) {
        // Check missing/unavailable foods later in the original item order.
        ids.stream().distinct().sorted().forEach(foodRepository::lockById);
    }

    @Transactional
    public FoodDto reserveStock(long id, int quantity) {
        Food food = lockFood(id);
        requireActive(food);
        if (food.getStockQuantity() < quantity) {
            throw BusinessException.conflict("INSUFFICIENT_STOCK", "Món \"" + food.getName() + "\" không đủ tồn kho.");
        }
        food.setStockQuantity(food.getStockQuantity() - quantity);
        return FoodDto.fromEntity(food);
    }

    @Transactional
    public void releaseStock(long id, int quantity) {
        Food food = lockFood(id);
        food.setStockQuantity(food.getStockQuantity() + quantity);
    }

    private Food findFood(long id) {
        return foodRepository.findById(id).orElseThrow(FoodService::foodNotFound);
    }

    private Food lockFood(long id) {
        return foodRepository.lockById(id).orElseThrow(FoodService::foodNotFound);
    }

    private void requireCategory(Long categoryId) {
        if (!categoryRepository.existsById(categoryId)) {
            throw BusinessException.notFound("CATEGORY_NOT_FOUND", "Không tìm thấy danh mục.");
        }
    }

    private static void requireActive(Food food) {
        if (!ACTIVE.equals(food.getStatus())) {
            throw BusinessException.conflict("FOOD_UNAVAILABLE", "Món \"" + food.getName() + "\" đã ngừng bán.");
        }
    }

    private static BusinessException foodNotFound() {
        return BusinessException.notFound("FOOD_NOT_FOUND", "Không tìm thấy món ăn.");
    }

    private static BusinessException duplicateName() {
        return BusinessException.conflict("FOOD_NAME_CONFLICT", "Tên món ăn đã tồn tại trong thực đơn.");
    }

    private static String escapeLike(String keyword) {
        return keyword.replace("!", "!!").replace("%", "!%").replace("_", "!_");
    }
}
