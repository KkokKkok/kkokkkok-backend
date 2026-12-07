package com.kkokkkok.backend.web.dto;

import jakarta.validation.constraints.NotNull;
import java.time.LocalDate;

/** User-entered capture date (YYYY-MM-DD) for a photo whose EXIF has no date. No time of day. */
public record CapturedDateRequest(@NotNull LocalDate capturedDate) {}
