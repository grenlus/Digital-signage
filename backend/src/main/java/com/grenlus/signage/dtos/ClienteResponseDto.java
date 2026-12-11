package com.grenlus.signage.dtos;

import java.time.Instant;

public record ClienteResponseDto(
        Long id,
        String nombre,
        String cuit,
        String email,
        String telefono,
        Boolean activo,
        Instant fechaAlta
) {}
