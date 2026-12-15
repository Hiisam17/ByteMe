package org.example;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.example.common.BusinessException;
import org.example.dto.FoodDto;
import org.example.dto.FoodRequest;
import org.example.dto.FoodStock;
import org.example.entity.Food;
import org.example.repository.CategoryRepository;
import org.example.repository.FoodRepository;
import org.example.service.FoodService;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

class FoodServiceTest {
    private final FoodRepository foods = mock(FoodRepository.class);
    private final CategoryRepository categories = mock(CategoryRepository.class);
    private final FoodService service = new FoodService(foods, categories);

    private static FoodRequest request(String name) {
        return request(1L, name);
    }

    private static FoodRequest request(long categoryId, String name) {
        return new FoodRequest(categoryId, name, null, new BigDecimal("50000"), null, null, null);
    }

    private static Food food(long id, int stock, String status) {
        return Food.builder().id(id).categoryId(1L).name("Phở").price(new BigDecimal("40000.00"))
                .stockQuantity(stock).status(status).build();
    }

    private static void assertError(BusinessException.Type type, String code, org.junit.jupiter.api.function.Executable action) {
        var error = assertThrows(BusinessException.class, action);
        assertEquals(type, error.type());
        assertEquals(code, error.code());
    }

    @Test void updateWithoutStockOrStatusKeepsCurrentValues() {
        var food = food(7, 25, "INACTIVE");
        when(foods.lockById(7L)).thenReturn(Optional.of(food));
        when(categories.existsById(1L)).thenReturn(true);

        var result = service.updateFood(7L, request("Phở bò"));

        assertEquals(25, result.stockQuantity());
        assertEquals("INACTIVE", result.status());
        assertEquals(new BigDecimal("50000"), result.price());
        assertEquals("Phở bò", food.getName());
    }

    @Test void updateChecksFoodCategoryAndNameOfOtherFoods() {
        assertError(BusinessException.Type.NOT_FOUND, "FOOD_NOT_FOUND", () -> service.updateFood(7L, request("Phở")));
        when(foods.lockById(7L)).thenReturn(Optional.of(food(7, 25, "ACTIVE")));
        assertError(BusinessException.Type.NOT_FOUND, "CATEGORY_NOT_FOUND", () -> service.updateFood(7L, request(2L, "Phở")));
        when(categories.existsById(1L)).thenReturn(true);
        when(foods.existsByNameAndIdNot("Phở Gà", 7L)).thenReturn(true);
        assertError(BusinessException.Type.CONFLICT, "FOOD_NAME_CONFLICT", () -> service.updateFood(7L, request(" Phở Gà ")));
        assertEquals("Phở", service.updateFood(7L, request("Phở")).name());
    }

    @Test void deleteOnlyStopsSelling() {
        var food = food(7, 25, "ACTIVE");
        when(foods.lockById(7L)).thenReturn(Optional.of(food));
        service.deleteFood(7L);
        assertEquals("INACTIVE", food.getStatus());
        verify(foods, never()).delete(any());
    }

    @Test void createUsesDefaultsAndChecksNameAcrossWholeMenu() {
        when(categories.existsById(1L)).thenReturn(true);
        when(foods.save(any())).thenAnswer(call -> call.getArgument(0));

        var created = service.createFood(request("  Cơm Gà "));
        assertEquals("Cơm Gà", created.name());
        assertEquals(0, created.stockQuantity());
        assertEquals("ACTIVE", created.status());
        verify(foods).existsByName("Cơm Gà");

        when(foods.existsByName("CƠM GÀ")).thenReturn(true);
        assertError(BusinessException.Type.CONFLICT, "FOOD_NAME_CONFLICT", () -> service.createFood(request("CƠM GÀ")));
    }

    @Test void missingCategoryOrFoodIsNotFound() {
        assertError(BusinessException.Type.NOT_FOUND, "CATEGORY_NOT_FOUND", () -> service.createFood(request("Phở")));
        assertError(BusinessException.Type.NOT_FOUND, "CATEGORY_NOT_FOUND", () -> service.getActiveFoods(9L));
        assertError(BusinessException.Type.NOT_FOUND, "FOOD_NOT_FOUND", () -> service.getFoodById(9L));
        assertError(BusinessException.Type.NOT_FOUND, "FOOD_NOT_FOUND", () -> service.deleteFood(9L));
        when(foods.findById(8L)).thenReturn(Optional.of(food(8, 3, "INACTIVE")));
        assertError(BusinessException.Type.NOT_FOUND, "FOOD_NOT_FOUND", () -> service.getFoodById(8L));
    }

    @Test void searchEscapesLikeWildcardsAndRejectsBadKeywords() {
        service.searchFoods(" 50%_off! ", null);
        verify(foods).searchActive("50!%!_off!!", null);
        for (String keyword : new String[]{null, " ", "x".repeat(101)}) {
            assertError(BusinessException.Type.INVALID, "VALIDATION_ERROR", () -> service.searchFoods(keyword, null));
        }
    }

    @Test void warmMenuKeepsOrderAndReadsStockForAllResultsInOneQuery() {
        when(foods.findActive(null)).thenReturn(List.of(food(2, 4, "ACTIVE"), food(7, 3, "ACTIVE")));
        when(foods.findActiveStockByIds(any()))
                .thenReturn(List.of(new FoodStock(7L, 5), new FoodStock(2L, 0)));

        var cold = service.getActiveFoods(null);
        var warm = service.getActiveFoods(null);

        assertEquals(List.of(4, 3), cold.stream().map(FoodDto::stockQuantity).toList());
        assertEquals(List.of(2L, 7L), warm.stream().map(FoodDto::id).toList());
        assertEquals(List.of(0, 5), warm.stream().map(FoodDto::stockQuantity).toList());
        assertEquals(cold.getFirst().price(), warm.getFirst().price());
        verify(foods).findActive(null);
        verify(foods).findActiveStockByIds(argThat(ids -> Set.copyOf(ids).equals(Set.of(2L, 7L))));
    }

    @Test void warmSearchKeepsCategoryAndTrimmedKeywordInCacheKey() {
        when(categories.existsById(1L)).thenReturn(true);
        when(foods.searchActive("50!%!_off!!", 1L)).thenReturn(List.of(food(2, 3, "ACTIVE")));
        when(foods.findActiveStockByIds(any())).thenReturn(List.of(new FoodStock(2L, 1)));

        assertEquals(3, service.searchFoods(" 50%_off! ", 1L).getFirst().stockQuantity());
        assertEquals(1, service.searchFoods("50%_off!", 1L).getFirst().stockQuantity());
        assertTrue(service.searchFoods("50%_off!", null).isEmpty());

        verify(foods).searchActive("50!%!_off!!", 1L);
        verify(foods).searchActive("50!%!_off!!", null);
        verify(foods).findActiveStockByIds(any());
    }

    @Test void committedUpdateRefreshesMenuAndSearchResults() {
        var old = food(2, 3, "ACTIVE");
        var updated = food(2, 3, "ACTIVE");
        when(foods.findActive(null)).thenReturn(List.of(old)).thenReturn(List.of(updated));
        when(foods.searchActive("Phở", null)).thenReturn(List.of(old)).thenReturn(List.of(updated));
        when(foods.findActiveStockByIds(any())).thenReturn(List.of(new FoodStock(2L, 3)));
        when(foods.lockById(2L)).thenReturn(Optional.of(updated));
        when(categories.existsById(1L)).thenReturn(true);
        service.getActiveFoods(null);
        service.searchFoods("Phở", null);

        var callbacks = updateInTransaction("Phở bò");
        assertEquals("Phở", service.getActiveFoods(null).getFirst().name());
        assertEquals("Phở", service.searchFoods("Phở", null).getFirst().name());
        callbacks.forEach(TransactionSynchronization::afterCommit);
        callbacks.forEach(callback -> callback.afterCompletion(TransactionSynchronization.STATUS_COMMITTED));

        assertEquals("Phở bò", service.getActiveFoods(null).getFirst().name());
        assertEquals("Phở bò", service.searchFoods("Phở", null).getFirst().name());
        verify(foods, times(2)).findActive(null);
        verify(foods, times(2)).searchActive("Phở", null);
    }

    @Test void rolledBackUpdateKeepsExistingMenuCache() {
        when(foods.findActive(null)).thenReturn(List.of(food(2, 3, "ACTIVE")));
        when(foods.findActiveStockByIds(any())).thenReturn(List.of(new FoodStock(2L, 3)));
        when(foods.lockById(2L)).thenReturn(Optional.of(food(2, 3, "ACTIVE")));
        when(categories.existsById(1L)).thenReturn(true);
        service.getActiveFoods(null);

        var callbacks = updateInTransaction("Phở bò");
        callbacks.forEach(callback -> callback.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));

        assertEquals("Phở", service.getActiveFoods(null).getFirst().name());
        verify(foods).findActive(null);
        verify(foods).findActiveStockByIds(any());
    }

    private List<TransactionSynchronization> updateInTransaction(String name) {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            service.updateFood(2L, request(name));
            return TransactionSynchronizationManager.getSynchronizations();
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test void cartCanOnlyAddExistingActiveFood() {
        when(foods.findById(1L)).thenReturn(Optional.of(food(1, 0, "ACTIVE")));
        when(foods.findById(2L)).thenReturn(Optional.of(food(2, 5, "INACTIVE")));
        assertEquals(1L, service.getAvailableFood(1).id());
        assertError(BusinessException.Type.CONFLICT, "FOOD_UNAVAILABLE", () -> service.getAvailableFood(2));
        assertError(BusinessException.Type.NOT_FOUND, "FOOD_NOT_FOUND", () -> service.getAvailableFood(3));
    }

    @Test void findByIdsReturnsDisplayInfoKeyedById() {
        when(foods.findAllById(List.of(1L, 2L))).thenReturn(List.of(food(1, 5, "ACTIVE"), food(2, 0, "INACTIVE")));
        var result = service.findByIds(List.of(1L, 2L));
        assertEquals(2, result.size());
        assertEquals("INACTIVE", result.get(2L).status());
    }

    @Test void locksDistinctFoodIdsInAscendingOrder() {
        service.lockStockRows(List.of(7L, 2L, 7L));
        var sequence = inOrder(foods);
        sequence.verify(foods).lockById(2L);
        sequence.verify(foods).lockById(7L);
        verifyNoMoreInteractions(foods);
    }

    @Test void reserveStockChecksAndDecrements() {
        var food = food(1, 5, "ACTIVE");
        when(foods.lockById(1L)).thenReturn(Optional.of(food));
        var snapshot = service.reserveStock(1, 5);
        assertEquals(0, food.getStockQuantity());
        assertEquals("Phở", snapshot.name());
        assertEquals(new BigDecimal("40000.00"), snapshot.price());
        assertError(BusinessException.Type.CONFLICT, "INSUFFICIENT_STOCK", () -> service.reserveStock(1, 1));
        assertEquals(0, food.getStockQuantity());

        when(foods.lockById(2L)).thenReturn(Optional.of(food(2, 5, "INACTIVE")));
        assertError(BusinessException.Type.CONFLICT, "FOOD_UNAVAILABLE", () -> service.reserveStock(2, 1));
        assertError(BusinessException.Type.NOT_FOUND, "FOOD_NOT_FOUND", () -> service.reserveStock(3, 1));
    }

    @Test void checkoutErrorsNameTheFood() {
        when(foods.lockById(1L)).thenReturn(Optional.of(food(1, 0, "ACTIVE")));
        when(foods.lockById(2L)).thenReturn(Optional.of(food(2, 5, "INACTIVE")));
        assertEquals("Món \"Phở\" không đủ tồn kho.",
                assertThrows(BusinessException.class, () -> service.reserveStock(1, 1)).getMessage());
        assertEquals("Món \"Phở\" đã ngừng bán.",
                assertThrows(BusinessException.class, () -> service.reserveStock(2, 1)).getMessage());
    }

    @Test void releaseStockRestoresEvenForInactiveFood() {
        var food = food(2, 1, "INACTIVE");
        when(foods.lockById(2L)).thenReturn(Optional.of(food));
        service.releaseStock(2, 3);
        assertEquals(4, food.getStockQuantity());
        assertError(BusinessException.Type.NOT_FOUND, "FOOD_NOT_FOUND", () -> service.releaseStock(3, 1));
    }
}
