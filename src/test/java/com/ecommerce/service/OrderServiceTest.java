package com.ecommerce.service;

import com.ecommerce.dto.CreateOrderRequestDTO;
import com.ecommerce.dto.OrderItemRequestDTO;
import com.ecommerce.dto.OrderResponseDTO;
import com.ecommerce.entity.*;
import com.ecommerce.exception.*;
import com.ecommerce.mapper.OrderMapper;
import com.ecommerce.repository.IdempotencyRecordRepository;
import com.ecommerce.repository.OrderRepository;
import com.ecommerce.repository.ProductRepository;
import com.ecommerce.repository.UserRepository;
import com.ecommerce.security.AuthenticatedUser;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mapstruct.factory.Mappers;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
public class OrderServiceTest {

    @Mock
    private OrderRepository orderRepository;

    @Mock
    private ProductRepository productRepository;

    @Mock
    private UserRepository userRepository;

    @Spy
    private OrderMapper orderMapper = Mappers.getMapper(OrderMapper.class);

    @InjectMocks
    private OrderService orderService;

    @Mock
    private IdempotencyRecordRepository idempotencyRecordRepository;

    @BeforeEach
    void stubAuthenticatedCustomer() {
        // Order creation resolves the customer's email and name from the account
        // behind the authenticated principal.
        lenient().when(userRepository.findById(1L))
                .thenReturn(Optional.of(new User(
                        "customer@example.com",
                        "test-password-hash",
                        "John Doe",
                        Role.CUSTOMER
                )));
    }

    @Test
    void createOrder_shouldCreateOrderAndDeductStock() {
        // Arrange
        Product product = createProduct(1L, "Test Product", "100.00", 10);

        when(productRepository.findById(1L))
                .thenReturn(Optional.of(product));

        when(orderRepository.save(any(Order.class)))
                .thenAnswer(invocation -> {
                    Order order = invocation.getArgument(0);
                    order.setId(1L);
                    return order;
                });

        CreateOrderRequestDTO request = createOrderRequest(1L, 2);

        // Act
        OrderResponseDTO response = orderService.createOrder(request, currentUser());

        // Assert
        assertNotNull(response);
        assertEquals(1L, response.getId());
        assertEquals("customer@example.com", response.getCustomerEmail());
        assertEquals("John Doe", response.getCustomerName());
        assertEquals("123 Main St", response.getShippingAddress());
        assertEquals(OrderStatus.PENDING, response.getStatus());
        assertEquals(new BigDecimal("200.00"), response.getTotalAmount());
        assertEquals(1, response.getOrderItems().size());
        assertEquals(8, product.getInventory().getStock());

        assertEquals(2, response.getOrderItems().get(0).getQuantity());

        assertEquals(
                new BigDecimal("100.00"),
                response.getOrderItems().get(0).getUnitPrice()
        );

        assertEquals(
                new BigDecimal("200.00"),
                response.getOrderItems().get(0).getSubtotal()
        );

        assertEquals(
                1L,
                response.getOrderItems().get(0).getProductId()
        );

        assertEquals(
                "Test Product",
                response.getOrderItems().get(0).getProductName()
        );

        verify(productRepository).findById(1L);
        verify(orderRepository).save(any(Order.class));
    }

    @Test
    void createOrder_shouldThrowWhenStockIsInsufficient() {
        Product product = createProduct(1L, "Test Product", "100.00", 2);

        when(productRepository.findById(1L))
                .thenReturn(Optional.of(product));

        CreateOrderRequestDTO request = createOrderRequest(1L, 5);

        assertThrows(
                InsufficientStockException.class,
                () -> orderService.createOrder(request, currentUser())
        );

        assertEquals(2, product.getInventory().getStock());
        verify(orderRepository, never()).save(any(Order.class));
    }

    @Test
    void createOrder_shouldRejectDuplicateProductIds() {
        Product product = createProduct(1L, "Test Product", "100.00", 10);

        when(productRepository.findById(1L))
                .thenReturn(Optional.of(product));

        CreateOrderRequestDTO request = new CreateOrderRequestDTO(
                null,
                List.of(
                        createOrderItemRequest(1L, 1),
                        createOrderItemRequest(1L, 2)
                )
        );

        assertThrows(
                InvalidRequestException.class,
                () -> orderService.createOrder(request, currentUser())
        );

        verify(orderRepository, never()).save(any(Order.class));
    }

    @Test
    void createOrder_shouldThrowWhenProductDoesNotExist() {
        when(productRepository.findById(99L))
                .thenReturn(Optional.empty());

        CreateOrderRequestDTO request = createOrderRequest(99L, 1);

        assertThrows(
                ProductNotFoundException.class,
                () -> orderService.createOrder(request, currentUser())
        );

        verify(orderRepository, never()).save(any(Order.class));
    }

    @Test
    void createOrder_shouldRejectInactiveProduct() {
        Product product = createProduct(
                1L,
                "Inactive Product",
                "100.00",
                10
        );

        product.setActive(false);

        when(productRepository.findById(1L))
                .thenReturn(Optional.of(product));

        CreateOrderRequestDTO request = createOrderRequest(1L, 2);

        assertThrows(
                InvalidRequestException.class,
                () -> orderService.createOrder(request, currentUser())
        );

        assertEquals(10, product.getInventory().getStock());

        verify(orderRepository, never()).save(any(Order.class));
    }

    @Test
    void createOrder_shouldRejectMissingPrincipal() {
        assertThrows(
                InvalidCredentialsException.class,
                () -> orderService.createOrder(createOrderRequest(1L, 1), null)
        );

        verify(orderRepository, never()).save(any(Order.class));
    }

    @Test
    void getOrderById_shouldThrowWhenOrderDoesNotExist() {
        when(orderRepository.findById(99L))
                .thenReturn(Optional.empty());

        assertThrows(
                OrderNotFoundException.class,
                () -> orderService.getOrderById(99L, currentUser())
        );
    }

    @Test
    void getOrderById_shouldReturnOrderWhenItExists() {
        Order order = new Order();
        order.setId(1L);
        order.setCustomerEmail("customer@example.com");
        order.setCustomerName("John Doe");
        order.setShippingAddress("123 Main St");
        order.setUserId(1L);
        order.setStatus(OrderStatus.PENDING);
        order.setTotalAmount(new BigDecimal("200.00"));

        when(orderRepository.findById(1L))
                .thenReturn(Optional.of(order));

        OrderResponseDTO response = orderService.getOrderById(1L, currentUser());

        assertNotNull(response);
        assertEquals(1L, response.getId());
        assertEquals("customer@example.com", response.getCustomerEmail());
        assertEquals("John Doe", response.getCustomerName());
        assertEquals("123 Main St", response.getShippingAddress());
        assertEquals(OrderStatus.PENDING, response.getStatus());
        assertEquals(new BigDecimal("200.00"), response.getTotalAmount());

        verify(orderRepository).findById(1L);
    }

    @Test
    void cancelOrder_shouldThrowWhenOrderDoesNotExist() {
        when(orderRepository.findById(99L))
                .thenReturn(Optional.empty());

        assertThrows(
                OrderNotFoundException.class,
                () -> orderService.cancelOrder(99L, currentUser())
        );

        verify(orderRepository, never()).save(any(Order.class));
    }

    @Test
    void cancelOrder_shouldRestoreStockAndMarkOrderCancelled() {
        Product product = createProduct(1L, "Test Product", "100.00", 8);

        Order order = new Order();
        order.setId(1L);
        order.setCustomerEmail("customer@example.com");
        order.setCustomerName("John Doe");
        order.setStatus(OrderStatus.PENDING);
        order.setTotalAmount(new BigDecimal("200.00"));
        order.setUserId(1L);

        OrderItem item = new OrderItem();
        item.setProduct(product);
        item.setQuantity(2);
        item.setUnitPrice(new BigDecimal("100.00"));

        order.addOrderItem(item);

        when(orderRepository.findById(1L))
                .thenReturn(Optional.of(order));

        when(orderRepository.save(any(Order.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        OrderResponseDTO response = orderService.cancelOrder(1L, currentUser());

        assertEquals(OrderStatus.CANCELLED, response.getStatus());
        assertEquals(10, product.getInventory().getStock());

        verify(orderRepository).save(order);
    }

    @Test
    void cancelOrder_shouldRejectAlreadyCancelledOrderWithoutRestoringStock() {
        Product product = createProduct(1L, "Test Product", "100.00", 8);

        Order order = new Order();
        order.setId(1L);
        order.setUserId(1L);
        order.setStatus(OrderStatus.CANCELLED);

        OrderItem item = new OrderItem();
        item.setProduct(product);
        item.setQuantity(2);
        item.setUnitPrice(new BigDecimal("100.00"));

        order.addOrderItem(item);

        when(orderRepository.findById(1L))
                .thenReturn(Optional.of(order));

        assertThrows(
                InvalidOrderStateException.class,
                () -> orderService.cancelOrder(1L, currentUser())
        );

        assertEquals(8, product.getInventory().getStock());

        verify(orderRepository, never()).save(any(Order.class));
    }

    @Test
    void createOrder_shouldRejectProductWithoutInventory() {
        Product product = new Product();
        product.setId(1L);
        product.setName("Product Without Inventory");
        product.setPrice(new BigDecimal("100.00"));
        product.setActive(true);
        product.setInventory(null);

        when(productRepository.findById(1L))
                .thenReturn(Optional.of(product));

        CreateOrderRequestDTO request = createOrderRequest(1L, 1);

        assertThrows(
                InventoryNotFoundException.class,
                () -> orderService.createOrder(request, currentUser())
        );

        verify(orderRepository, never()).save(any(Order.class));
    }

    @Test
    void cancelOrder_shouldRejectConfirmedOrder() {
        Order order = new Order();
        order.setId(1L);
        order.setUserId(1L);
        order.setStatus(OrderStatus.CONFIRMED);

        when(orderRepository.findById(1L))
                .thenReturn(Optional.of(order));

        assertThrows(
                InvalidOrderStateException.class,
                () -> orderService.cancelOrder(1L, currentUser())
        );

        verify(orderRepository, never()).save(any(Order.class));
    }

    private Product createProduct(
            Long id,
            String name,
            String price,
            int stock
    ) {
        Inventory inventory = new Inventory();
        inventory.setStock(stock);

        Product product = new Product();
        product.setId(id);
        product.setName(name);
        product.setPrice(new BigDecimal(price));
        product.setActive(true);
        product.setInventory(inventory);

        return product;
    }

    @Test
    void confirmOrder_shouldMarkPendingOrderAsConfirmed() {
        Order order = new Order();
        order.setId(1L);
        order.setStatus(OrderStatus.PENDING);

        when(orderRepository.findById(1L)).thenReturn(Optional.of(order));
        when(orderRepository.save(any(Order.class))).thenAnswer(inv -> inv.getArgument(0));

        OrderResponseDTO response = orderService.confirmOrder(1L);

        assertEquals(OrderStatus.CONFIRMED, response.getStatus());
        verify(orderRepository).save(order);
    }

    @Test
    void confirmOrder_shouldRejectCancelledOrder() {
        Order order = new Order();
        order.setId(1L);
        order.setStatus(OrderStatus.CANCELLED);

        when(orderRepository.findById(1L)).thenReturn(Optional.of(order));

        assertThrows(
                InvalidOrderStateException.class,
                () -> orderService.confirmOrder(1L)
        );
        verify(orderRepository, never()).save(any(Order.class));
    }

    private CreateOrderRequestDTO createOrderRequest(
            Long productId,
            int quantity
    ) {
        return new CreateOrderRequestDTO(
                "123 Main St",
                List.of(createOrderItemRequest(productId, quantity))
        );
    }

    private AuthenticatedUser currentUser() {
        return new AuthenticatedUser(1L, "customer@example.com", Role.CUSTOMER);
    }

    private OrderItemRequestDTO createOrderItemRequest(
            Long productId,
            int quantity
    ) {
        return new OrderItemRequestDTO(productId, quantity);
    }
}
