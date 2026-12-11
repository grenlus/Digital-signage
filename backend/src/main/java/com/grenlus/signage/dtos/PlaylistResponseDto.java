package com.grenlus.signage.dtos;

import java.time.Instant;

public record PlaylistResponseDto(
        Long id,
        String nombre,
        String descripcion,
        Boolean activo,
        Instant fechaCreacion,
        Long version,
        Long clienteId
) {}
