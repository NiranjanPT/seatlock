package com.seatlock.booking;

import com.seatlock.booking.payment.MockPaymentGateway;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/** Puts {@link TestPaymentGateway} in front of the application's mock payment provider. */
@TestConfiguration(proxyBeanMethods = false)
public class PaymentTestConfiguration {

    @Bean
    @Primary
    TestPaymentGateway testPaymentGateway(MockPaymentGateway mockPaymentGateway) {
        return new TestPaymentGateway(mockPaymentGateway);
    }
}
