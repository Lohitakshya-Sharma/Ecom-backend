package com.ecommerce;

import com.ecommerce.dto.CreateOrderRequestDTO;
import com.ecommerce.dto.OrderItemRequestDTO;
import com.ecommerce.dto.OrderResponseDTO;
import com.ecommerce.entity.Inventory;
import com.ecommerce.entity.OrderStatus;
import com.ecommerce.entity.Product;
import com.ecommerce.entity.Role;
import com.ecommerce.entity.User;
import com.ecommerce.exception.IdempotencyConflictException;
import com.ecommerce.exception.InvalidCredentialsException;
import com.ecommerce.repository.InventoryRepository;
import com.ecommerce.repository.OrderRepository;
import com.ecommerce.repository.ProductRepository;
import com.ecommerce.repository.UserRepository;
import com.ecommerce.security.AuthenticatedUser;
import com.ecommerce.service.OrderIdempotencyService;
import com.ecommerce.service.OrderService;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.math.BigDecimal;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;


class OrderIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private OrderService orderService;

    @Autowired
    private ProductRepository productRepository;

    @Autowired
    private InventoryRepository inventoryRepository;

    @Autowired
    private OrderRepository orderRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private OrderIdempotencyService orderIdempotencyService;

    private AuthenticatedUser currentUser;

    @BeforeEach
    void cleanDatabase() {
        orderRepository.deleteAll();
        productRepository.deleteAll();
        userRepository.deleteAll();

        User customer = userRepository.save(new User(
                "customer@example.com",
                "test-password-hash",
                "John Doe",
                Role.CUSTOMER
        ));
        currentUser = new AuthenticatedUser(customer.getId(), customer.getEmail(), Role.CUSTOMER);
    }

    @Test
    void shouldCreateOrderAndDeductInventory() {

        // Arrange: Create inventory and product together (cascade persists inventory)
        Inventory inventory = new Inventory();
        inventory.setStock(10);

        Product product = new Product();
        product.setName("Test Product");
        product.setDescription("Integration test product");
        product.setPrice(new BigDecimal("100.00"));
        product.setActive(true);
        product.setInventory(inventory);

        Product savedProduct = productRepository.save(product);
        Long inventoryId = savedProduct.getInventory().getId();

        // Arrange: Build order request using Record canonical constructor
        OrderItemRequestDTO itemRequest = new OrderItemRequestDTO(savedProduct.getId(), 2);

        CreateOrderRequestDTO request = new CreateOrderRequestDTO(
                "123 Main St, New York, NY",
                List.of(itemRequest)
        );

        // Act: Create the order through the real service
        OrderResponseDTO response = orderService.createOrder(request, currentUser);

        // Assert: Verify order response
        assertNotNull(response.id());
        assertEquals("customer@example.com", response.customerEmail());
        assertEquals("John Doe", response.customerName());
        assertEquals("123 Main St, New York, NY", response.shippingAddress());
        assertEquals(OrderStatus.PENDING, response.status());
        assertEquals(new BigDecimal("200.00"), response.totalAmount());

        assertEquals(1, response.orderItems().size());
        assertEquals(2, response.orderItems().get(0).quantity());

        Inventory updatedInventory = inventoryRepository
                .findById(inventoryId)
                .orElseThrow();

        assertEquals(8, updatedInventory.getStock());
    }

    @Test
    void shouldReturnOriginalOrderAndNotDoubleDeductStockOnDuplicateIdempotencyKey() {
        Inventory inventory = new Inventory();
        inventory.setStock(10);

        Product product = new Product();
        product.setName("USB-C Dock");
        product.setDescription("Thunderbolt dock");
        product.setPrice(new BigDecimal("200.00"));
        product.setActive(true);
        product.setInventory(inventory);

        Product savedProduct = productRepository.save(product);
        Long inventoryId = savedProduct.getInventory().getId();

        CreateOrderRequestDTO request = new CreateOrderRequestDTO(
                "Burla",
                List.of(new OrderItemRequestDTO(savedProduct.getId(), 3))
        );

        String key = "order-req-abc-123";
        OrderResponseDTO first = orderIdempotencyService.createOrder(key, request, currentUser);
        OrderResponseDTO replay = orderIdempotencyService.createOrder(key, request, currentUser);

        assertEquals(first.getId(), replay.getId());
        assertEquals(1, orderRepository.count());
        assertEquals(7, inventoryRepository.findById(inventoryId).orElseThrow().getStock());
    }

    @Test
    void shouldThrowConflictWhenReusingIdempotencyKeyWithDifferentPayload() {
        Inventory inventory = new Inventory();
        inventory.setStock(10);

        Product product = new Product();
        product.setName("Monitor Arm");
        product.setDescription("Heavy duty arm");
        product.setPrice(new BigDecimal("120.00"));
        product.setActive(true);
        product.setInventory(inventory);

        Product savedProduct = productRepository.save(product);

        String key = "order-req-xyz-999";
        orderIdempotencyService.createOrder(key, new CreateOrderRequestDTO(
                "Burla",
                List.of(new OrderItemRequestDTO(savedProduct.getId(), 1))
        ), currentUser);

        assertThrows(IdempotencyConflictException.class, () ->
                orderIdempotencyService.createOrder(key, new CreateOrderRequestDTO(
                        "Burla",
                        List.of(new OrderItemRequestDTO(savedProduct.getId(), 2))
                ), currentUser)
        );
    }

    @Test
    void shouldRejectIdempotentCreationWithoutPrincipalInsteadOfThrowingNpe() {
        Inventory inventory = new Inventory();
        inventory.setStock(10);

        Product product = new Product();
        product.setName("Docking Station");
        product.setDescription("Guard test product");
        product.setPrice(new BigDecimal("150.00"));
        product.setActive(true);
        product.setInventory(inventory);

        Product savedProduct = productRepository.save(product);

        CreateOrderRequestDTO request = new CreateOrderRequestDTO(
                "Burla",
                List.of(new OrderItemRequestDTO(savedProduct.getId(), 1))
        );

        // A missing principal must surface as the 401-mapped exception. Dereferencing
        // it would throw a NullPointerException, which the generic handler reports as
        // an opaque 500 instead of a missing credential.
        assertThrows(InvalidCredentialsException.class, () ->
                orderIdempotencyService.createOrder("key-with-null-principal", request, null)
        );

        assertEquals(0, orderRepository.count());
    }
}
