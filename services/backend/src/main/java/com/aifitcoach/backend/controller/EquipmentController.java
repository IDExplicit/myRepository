package com.aifitcoach.backend.controller;

import com.aifitcoach.backend.config.RequestContext;
import com.aifitcoach.backend.dto.EquipmentRecognitionDto;
import com.aifitcoach.backend.service.EquipmentService;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/equipment")
public class EquipmentController {

    private final EquipmentService equipmentService;

    public EquipmentController(EquipmentService equipmentService) {
        this.equipmentService = equipmentService;
    }

    /** multipart/form-data：file 是照片（JPEG / PNG / WebP，不超过 5 MB），hint 是可选的一句描述 */
    @PostMapping(path = "/recognize", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public EquipmentRecognitionDto recognize(@RequestPart("file") MultipartFile file,
                                             @RequestParam(name = "hint", required = false) String hint) {
        return equipmentService.recognize(RequestContext.requireUserId(), file, hint);
    }
}
