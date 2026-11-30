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
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.retry.annotation.Backoff;
import org.springframework.retry.annotation.Retryable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class OrderService {

    private final OrderRepository orderRepository;
    private final ProductRepository productRepository;
    private final UserRepository userRepository;
    private final OrderMapper orderMapper;
    private final IdempotencyRecordRepository idempotencyRecordRepository;

    public OrderService(OrderRepository orderRepository,
                        ProductRepository productRepository,
                        UserRepository userRepository,
                        OrderMapper orderMapper,
                        IdempotencyRecordRepository idempotencyRecordRepository) {
        this.orderRepository = orderRepository;
        this.productRepository = productRepository;
        this.userRepository = userRepository;
        this.orderMapper = orderMapper;
        this.idempotencyRecordRepository = idempotencyRecordRepository;
    }

    @Retryable(
            retryFor = ObjectOptimisticLockingFailureException.class,
            maxAttempts = 5,
            backoff = @Backoff(delay = 50, multiplier = 2, random = true)
    )
    @Transactional
    public OrderResponseDTO createOrder(CreateOrderRequestDTO request, AuthenticatedUser currentUser) {
        return executeCreateOrder(request, currentUser);
    }

    @Retryable(
            retryFor = ObjectOptimisticLockingFailureException.class,
            maxAttempts = 5,
            backoff = @Backoff(delay = 50, multiplier = 2, random = true)
    )
    @Transactional
    public OrderResponseDTO createOrderWithIdempotency(
            String idempotencyKey,
            String requestHash,
            CreateOrderRequestDTO request,
            AuthenticatedUser currentUser
    ) {
        OrderResponseDTO response = executeCreateOrder(request, currentUser);
        idempotencyRecordRepository.saveAndFlush(
                new IdempotencyRecord(currentUser.userId(), idempotencyKey, requestHash, response.id())
        );
        return response;
    }

    private OrderResponseDTO executeCreateOrder(CreateOrderRequestDTO request, AuthenticatedUser currentUser) {
        // Fail closed rather than dereference a missing principal.
        if (currentUser == null) {
            throw new InvalidCredentialsException("Authentication is required to create an order");
        }

        // The customer's identity comes from the authenticated account, never from
        // the request body, so it cannot be spoofed.
        User customer = userRepository.findById(currentUser.userId())
                .orElseThrow(() -> new InvalidCredentialsException(
                        "Authenticated account no longer exists"
                ));

        Order order = new Order();
        order.setUserId(customer.getId());
        order.setCustomerEmail(customer.getEmail());
        order.setCustomerName(customer.getFullName());
        order.setShippingAddress(request.shippingAddress());

        BigDecimal totalAmount = BigDecimal.ZERO;
        Set<Long> productIds = new HashSet<>();

        for (OrderItemRequestDTO itemRequest : request.items()) {
            Long productId = itemRequest.productId();

            if (!productIds.add(productId)) {
                throw new InvalidRequestException("Duplicate product ID: " + productId);
            }

            Product product = productRepository.findById(productId)
                    .orElseThrow(() -> new ProductNotFoundException(
                            "Product not found with ID: " + productId
                    ));

            if (!Boolean.TRUE.equals(product.getActive())) {
                throw new InvalidRequestException("Product is inactive: " + productId);
            }

            Inventory inventory = product.getInventory();

            if (inventory == null) {
                throw new InventoryNotFoundException(
                        "Inventory not found for product ID: " + productId
                );
            }

            Integer requestedQuantity = itemRequest.quantity();

            if (inventory.getStock() < requestedQuantity) {
                throw new InsufficientStockException(
                        "Insufficient stock for product ID: " + productId
                );
            }

            BigDecimal unitPrice = product.getPrice();

            OrderItem orderItem = new OrderItem();
            orderItem.setProduct(product);
            orderItem.setProductName(product.getName());
            orderItem.setQuantity(requestedQuantity);
            orderItem.setUnitPrice(unitPrice);

            order.addOrderItem(orderItem);

            totalAmount = totalAmount.add(orderItem.getSubtotal());
            inventory.setStock(inventory.getStock() - requestedQuantity);
        }

        order.setTotalAmount(totalAmount);
        order.setStatus(OrderStatus.PENDING);

        Order savedOrder = orderRepository.save(order);
        return orderMapper.toOrderResponseDTO(savedOrder);
    }

    @Transactional(readOnly = true)
    public OrderResponseDTO getOrderById(Long orderId, AuthenticatedUser currentUser) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new OrderNotFoundException(
                        "Order not found with ID: " + orderId
                ));

        verifyOwnership(order, currentUser);
        return orderMapper.toOrderResponseDTO(order);
    }

    @Transactional(readOnly = true)
    public Page<OrderResponseDTO> getOrdersForUser(Long userId, Pageable pageable) {
        Page<Long> idPage = orderRepository.findOrderIdsByUserId(userId, pageable);
        return hydrateOrderPage(idPage, pageable);
    }

    @Transactional(readOnly = true)
    public Page<OrderResponseDTO> getAllOrders(Pageable pageable) {
        Page<Long> idPage = orderRepository.findOrderIds(pageable);
        return hydrateOrderPage(idPage, pageable);
    }

    private Page<OrderResponseDTO> hydrateOrderPage(Page<Long> idPage, Pageable pageable) {
        if (idPage.isEmpty()) {
            return Page.empty(pageable);
        }

        List<Long> ids = idPage.getContent();
        Map<Long, Order> ordersById = orderRepository.findWithItemsByIdIn(ids)
                .stream()
                .collect(Collectors.toMap(Order::getId, Function.identity()));

        List<OrderResponseDTO> content = ids.stream()
                .map(ordersById::get)
                .filter(Objects::nonNull)
                .map(orderMapper::toOrderResponseDTO)
                .toList();

        return new PageImpl<>(content, pageable, idPage.getTotalElements());
    }

    @Transactional(readOnly = true)
    public List<OrderResponseDTO> getAllOrders() {
        return orderRepository.findAll()
                .stream()
                .map(orderMapper::toOrderResponseDTO)
                .toList();
    }

    @Transactional
    public OrderResponseDTO confirmOrder(Long orderId) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new OrderNotFoundException(
                        "Order not found with ID: " + orderId
                ));

        if (order.getStatus() != OrderStatus.PENDING) {
            throw new InvalidOrderStateException(
                    "Only pending orders can be confirmed"
            );
        }

        order.setStatus(OrderStatus.CONFIRMED);
        Order savedOrder = orderRepository.save(order);
        return orderMapper.toOrderResponseDTO(savedOrder);
    }

    @Transactional
    public OrderResponseDTO cancelOrder(Long orderId, AuthenticatedUser currentUser) {
        Order order = orderRepository.findById(orderId)
                .orElseThrow(() -> new OrderNotFoundException(
                        "Order not found with ID: " + orderId
                ));

        verifyOwnership(order, currentUser);

        if (order.getStatus() != OrderStatus.PENDING) {
            throw new InvalidOrderStateException(
                    "Only pending orders can be cancelled"
            );
        }

        for (OrderItem item : order.getOrderItems()) {
            Inventory inventory = item.getProduct().getInventory();

            if (inventory == null) {
                throw new InventoryNotFoundException(
                        "Inventory not found for product ID: "
                                + item.getProduct().getId()
                );
            }

            inventory.setStock(
                    inventory.getStock() + item.getQuantity()
            );
        }

        order.setStatus(OrderStatus.CANCELLED);
        Order savedOrder = orderRepository.save(order);
        return orderMapper.toOrderResponseDTO(savedOrder);
    }

    private void verifyOwnership(Order order, AuthenticatedUser currentUser) {
        if (currentUser == null) {
            throw new InvalidCredentialsException(
                    "Authentication is required to access order ID: " + order.getId()
            );
        }
        if (currentUser.isAdmin()) {
            return;
        }
        if (order.getUserId() == null || !order.getUserId().equals(currentUser.userId())) {
            throw new OrderAccessDeniedException(
                    "You are not authorized to access order ID: " + order.getId()
            );
        }
    }
}
