package com.kkokkkok.backend.web.controller;

import com.kkokkkok.backend.service.InspectionService;
import com.kkokkkok.backend.web.dto.*;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.UUID;
import java.util.List;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/inspections")
public class InspectionController {
    private final InspectionService service;
    private final com.kkokkkok.backend.service.RecordDeletionService deletion;
    public InspectionController(InspectionService service, com.kkokkkok.backend.service.RecordDeletionService deletion) {
        this.service=service; this.deletion=deletion;
    }
    @PostMapping(consumes=MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<InspectionResponse> create(@Valid @RequestBody InspectionRequest request,
            @RequestHeader("Idempotency-Key") UUID requestId) {
        var result=service.create(request,requestId);
        return ResponseEntity.accepted().location(URI.create("/api/inspections/"+result.inspectionId())).body(result);
    }
    @GetMapping("/{id}")
    public InspectionResponse get(@PathVariable UUID id) {return service.get(id);}

    @PostMapping("/{id}/cancel")
    public ResponseEntity<Void> cancel(@PathVariable UUID id) { service.cancel(id); return ResponseEntity.noContent().build(); }

    /** Deletes this record; when it was the photo's last one, the photo goes too. */
    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable UUID id) { deletion.deleteInspection(id); return ResponseEntity.noContent().build(); }

    @GetMapping(params = "assetId")
    public List<InspectionHistoryItem> history(@RequestParam UUID assetId) { return service.history(assetId); }
}
