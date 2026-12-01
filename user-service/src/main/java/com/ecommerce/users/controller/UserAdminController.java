package com.ecommerce.users.controller;

import com.ecommerce.users.dto.UserAdminResponseDto;
import com.ecommerce.users.service.UserService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import com.ecommerce.common.exception.BadRequestException;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/admin/users")
@RequiredArgsConstructor
public class UserAdminController {

    private static final java.util.Set<String> SORTABLE = java.util.Set.of("id", "email", "lastName", "firstName", "createdAt");

    private final UserService userService;

    @GetMapping
    public ResponseEntity<Page<UserAdminResponseDto>> getUsers(
            @RequestParam(required = false) String search,
            @PageableDefault(size = 20, sort = "id", direction = Sort.Direction.DESC) Pageable pageable) {
        // Audit A-10 : un tri sur un champ inconnu (« password ») donnait une 500 ; seules ces colonnes sont triables.
        for (Sort.Order order : pageable.getSort()) {
            if (!SORTABLE.contains(order.getProperty())) {
                throw new BadRequestException("sort must be one of " + SORTABLE);
            }
        }
        if (pageable.getPageNumber() < 0) {
            throw new BadRequestException("page must be positive or zero");
        }
        return ResponseEntity.ok(userService.getUsers(search, pageable));
    }
}