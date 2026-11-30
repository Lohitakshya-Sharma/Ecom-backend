package com.ecommerce.service;

import com.ecommerce.dto.CreateOrderRequestDTO;
import com.ecommerce.dto.OrderItemRequestDTO;
import com.ecommerce.dto.OrderResponseDTO;
import com.ecommerce.entity.IdempotencyRecord;
import com.ecommerce.exception.IdempotencyConflictException;
import com.ecommerce.exception.InvalidCredentialsException;
import com.ecommerce.exception.InvalidRequestException;
import com.ecommerce.repository.IdempotencyRecordRepository;
import com.ecommerce.security.AuthenticatedUser;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Collectors;

@Service
public class OrderIdempotencyService {

    private static final int MAX_KEY_LENGTH = 128;

    private final OrderService orderService;
    private final IdempotencyRecordRepository idempotencyRecordRepository;

    public OrderIdempotencyService(
            OrderService orderService,
            IdempotencyRecordRepository idempotencyRecordRepository
    ) {
        this.orderService = orderService;
        this.idempotencyRecordRepository = idempotencyRecordRepository;
    }

    public OrderResponseDTO createOrder(
            String rawIdempotencyKey,
            CreateOrderRequestDTO request,
            AuthenticatedUser currentUser
    ) {
        if (currentUser == null) {
            throw new InvalidCredentialsException("Authentication is required to create an order");
        }

        if (rawIdempotencyKey == null || rawIdempotencyKey.isBlank()) {
            return orderService.createOrder(request, currentUser);
        }

        String idempotencyKey = rawIdempotencyKey.trim();
        if (idempotencyKey.length() > MAX_KEY_LENGTH) {
            throw new InvalidRequestException("Idempotency-Key header must not exceed 128 characters");
        }

        // Keys are scoped per account: the same key used by another customer is a
        // different key, so it can never replay (and leak) someone else's order.
        Long userId = currentUser.userId();
        String requestHash = computeRequestHash(request, userId);

        Optional<IdempotencyRecord> existing = idempotencyRecordRepository
                .findByUserIdAndIdempotencyKey(userId, idempotencyKey);
        if (existing.isPresent()) {
            return resolveExistingRecord(existing.get(), requestHash, currentUser);
        }

        try {
            return orderService.createOrderWithIdempotency(idempotencyKey, requestHash, request, currentUser);
        } catch (DataIntegrityViolationException ex) {
            IdempotencyRecord concurrentRecord = idempotencyRecordRepository
                    .findByUserIdAndIdempotencyKey(userId, idempotencyKey)
                    .orElseThrow(() -> ex);
            return resolveExistingRecord(concurrentRecord, requestHash, currentUser);
        }
    }

    private OrderResponseDTO resolveExistingRecord(
            IdempotencyRecord record,
            String incomingHash,
            AuthenticatedUser currentUser
    ) {
        if (!record.getRequestHash().equals(incomingHash)) {
            throw new IdempotencyConflictException(
                    "Idempotency-Key '" + record.getIdempotencyKey() + "' was already used with a different request payload"
            );
        }
        // Replayed orders still go through the normal ownership check.
        return orderService.getOrderById(record.getOrderId(), currentUser);
    }

    private String computeRequestHash(CreateOrderRequestDTO request, Long userId) {
        String itemsCanonical = request.items().stream()
                .map(this::formatItem)
                .collect(Collectors.joining(","));

        String canonicalPayload = String.join("|",
                userId.toString(),
                Objects.toString(request.shippingAddress(), "").trim(),
                itemsCanonical
        );

        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashBytes = digest.digest(canonicalPayload.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hashBytes);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", e);
        }
    }

    private String formatItem(OrderItemRequestDTO item) {
        return item.productId() + ":" + item.quantity();
    }
}
