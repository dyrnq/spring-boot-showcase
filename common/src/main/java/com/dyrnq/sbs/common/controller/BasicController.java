package com.dyrnq.sbs.common.controller;

import com.dyrnq.sbs.common.dto.RequestDTO;
import com.dyrnq.sbs.common.dto.RequestData;
import com.dyrnq.sbs.common.dto.ResponseDTO;
import com.dyrnq.sbs.common.dto.ResponseData;
import com.dyrnq.sbs.common.service.BasicService;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
public class BasicController {

    private static final Logger log = LoggerFactory.getLogger(BasicController.class);

    @Autowired
    private BasicService basicService;

    @RequestMapping(value = "/get", method = RequestMethod.GET, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseDTO<ResponseData> getRequest() {
        log.info("Basic controller : getRequest method");
        return basicService.getMethod();
    }

    @RequestMapping(value = "/post", method = RequestMethod.POST, consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseDTO<ResponseData> postRequest(@RequestBody RequestDTO<RequestData> requestDTO) {
        log.info("Basic controller : postRequest method");
        if (requestDTO == null || requestDTO.getData() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "The 'data' field is required.");
        }
        return basicService.postMethod(requestDTO);
    }

    @GetMapping(value = "/hello/{length}", produces = MediaType.APPLICATION_JSON_VALUE )
    public ResponseEntity<String> hello(@PathVariable int length) {
        return ResponseEntity.ok().body(StringUtils.repeat("0", length));
    }

}
