package com.example.notification.mapper;

import org.mapstruct.Mapper;
import org.mapstruct.ReportingPolicy;

import com.example.notification.dto.NotificationResponse;
import com.example.notification.entity.Notification;

@Mapper(componentModel = "spring", unmappedTargetPolicy = ReportingPolicy.ERROR)
public interface NotificationMapper {
    NotificationResponse toResponse(Notification notification);
}
