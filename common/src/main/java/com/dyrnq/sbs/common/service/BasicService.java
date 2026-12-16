package com.dyrnq.sbs.common.service;

import com.dyrnq.sbs.common.dto.RequestDTO;
import com.dyrnq.sbs.common.dto.RequestData;
import com.dyrnq.sbs.common.dto.ResponseDTO;
import com.dyrnq.sbs.common.dto.ResponseData;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class BasicService {

    private static final Logger log = LoggerFactory.getLogger(BasicService.class);

    public ResponseDTO<ResponseData> getMethod() {
        ResponseDTO<ResponseData> response = new ResponseDTO<>();
        log.info("Basic service : getMethod method");
        ResponseData res = new ResponseData("get", 1);
        response.setMetaData("success");
        response.setData(res);
        return response;
    }

    public ResponseDTO<ResponseData> postMethod(RequestDTO<RequestData> requestDTO) {
        ResponseDTO<ResponseData> response = new ResponseDTO<>();
        log.info("Basic service : postMethod method");
        ResponseData res = new ResponseData(requestDTO.getData().getField1(), requestDTO.getData().getField2());
        response.setMetaData("success");
        response.setData(res);
        return response;
    }
}
