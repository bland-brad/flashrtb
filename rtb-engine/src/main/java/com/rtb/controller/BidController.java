package com.rtb.controller;

import com.rtb.common.ApiResponse;
import com.rtb.dto.BidRequest;
import com.rtb.dto.BidResult;
import com.rtb.service.BidService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** 竞价入口：只做参数接收与响应包装，业务在 BidService。 */
@RestController
public class BidController {

    private final BidService bidService;

    public BidController(BidService bidService) {
        this.bidService = bidService;
    }

    @PostMapping("/bid")
    public ApiResponse<BidResult> bid(@Valid @RequestBody BidRequest req) {
        return ApiResponse.ok(bidService.bid(req));
    }
}
