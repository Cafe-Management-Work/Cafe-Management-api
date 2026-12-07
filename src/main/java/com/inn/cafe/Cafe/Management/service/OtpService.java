package com.inn.cafe.Cafe.Management.service;

import com.inn.cafe.Cafe.Management.customExceptions.InvalidEmailException;
import com.inn.cafe.Cafe.Management.pojo.OtpData;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import java.util.Date;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

@Slf4j
@Service
@RequiredArgsConstructor
public class OtpService {

    private final JavaMailSender mailSender;

    private final RestTemplate restTemplate = new RestTemplate();

    // In-memory storage mapping normalized Email -> OtpData
    private final Map<String, OtpData> otpCache = new ConcurrentHashMap<>();

    // Standard regex for email validation
    private static final String EMAIL_REGEX = "^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,6}$";

    @Value("${email.verification.enabled:false}")
    private boolean verificationEnabled;

    @Value("${email.verification.url:https://emailreputation.abstractapi.com/v1/}")
    private String verificationApiUrl;

    @Value("${email.verification.api-key:}")
    private String verificationApiKey;

    private String normalizeEmail(String email) {
        return email == null ? "" : email.trim().toLowerCase();
    }

    private boolean isDeliverableEmail(String email) {
        if (!verificationEnabled) {
            return true;
        }

        if (verificationApiKey == null || verificationApiKey.isBlank()) {
            throw new InvalidEmailException("Email verification API key is not configured.");
        }

        try {
            String url = UriComponentsBuilder
                    .fromUriString(verificationApiUrl)
                    .queryParam("api_key", verificationApiKey)
                    .queryParam("email", email)
                    .toUriString();

            @SuppressWarnings("unchecked")
            Map<String, Object> response = restTemplate.getForObject(url, Map.class);
            log.info("Email verification response for {}: {}", email, response);

            if (response == null) {
                return false;
            }

            Object deliverabilityObj = response.get("email_deliverability");
            if (deliverabilityObj instanceof Map<?, ?> deliverabilityMap) {
                String status = String.valueOf(deliverabilityMap.get("status"));
                return "deliverable".equalsIgnoreCase(status);
            }

            return false;
        } catch (Exception ex) {
            log.error("Email verification API error for {}: {}", email, ex.getMessage());
            return false;
        }
    }

    public String sendOtp(String email) {
        String normalizedEmail = normalizeEmail(email);

        // 1. Check if email is null/blank or doesn't match a valid format
        if (normalizedEmail.isEmpty() || !Pattern.matches(EMAIL_REGEX, normalizedEmail)) {
            throw new InvalidEmailException("Please provide a valid email address.");
        }

        // 2. Check mailbox deliverability when enabled
        if (!isDeliverableEmail(normalizedEmail)) {
            throw new InvalidEmailException("This email address is not valid or cannot receive emails.");
        }

        try {
            // Generate a 6-digit random OTP
            String generatedOtp = String.valueOf(100000 + new Random().nextInt(900000));

            // Set expiration time to 10 minutes from now
            Date expiryTime = new Date(System.currentTimeMillis() + 10 * 60 * 1000);

            // Store in memory cache
            otpCache.put(normalizedEmail, new OtpData(generatedOtp, expiryTime));

            // Send email
            SimpleMailMessage message = new SimpleMailMessage();
            message.setTo(normalizedEmail);
            message.setSubject("Cafe Management System - Email Verification OTP");
            message.setText("Your verification OTP is: " + generatedOtp + "\nIt is valid for 10 minutes.");
            mailSender.send(message);

            return "OTP sent successfully.";
        } catch (InvalidEmailException ex) {
            throw ex;
        } catch (Exception e) {
            otpCache.remove(normalizedEmail);
            throw new InvalidEmailException("Failed to send OTP. Please check the email address.");
        }
    }

    // Validates OTP without removing it so /signup can consume it afterward
    public boolean verifyOtp(String email, String submittedOtp) {
        String normalizedEmail = normalizeEmail(email);
        String cleanedOtp = submittedOtp == null ? "" : submittedOtp.trim();

        OtpData storedData = otpCache.get(normalizedEmail);
        if (storedData == null) {
            return false;
        }

        return storedData.otp().equals(cleanedOtp) && new Date().before(storedData.expirationTime());
    }

    // Validates and removes OTP from cache upon final signup completion
    public boolean consumeOtp(String email, String submittedOtp) {
        String normalizedEmail = normalizeEmail(email);
        String cleanedOtp = submittedOtp == null ? "" : submittedOtp.trim();

        OtpData storedData = otpCache.get(normalizedEmail);
        if (storedData == null) {
            return false;
        }

        if (storedData.otp().equals(cleanedOtp) && new Date().before(storedData.expirationTime())) {
            otpCache.remove(normalizedEmail);
            return true;
        }

        return false;
    }
}