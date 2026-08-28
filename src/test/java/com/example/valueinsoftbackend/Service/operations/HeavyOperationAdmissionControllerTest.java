package com.example.valueinsoftbackend.Service.operations;

import com.example.valueinsoftbackend.ExceptionPack.HeavyOperationBusyException;
import com.example.valueinsoftbackend.Service.operations.HeavyOperationAdmissionController.Lease;
import com.example.valueinsoftbackend.Service.operations.HeavyOperationAdmissionController.Operation;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;

class HeavyOperationAdmissionControllerTest {

    @Test
    void allowsOneActiveAndTwoWaitersThenRejectsFourthCompany() throws Exception {
        HeavyOperationAdmissionController controller = controller(Duration.ofSeconds(2));
        Lease active = controller.acquire(1, Operation.PDF);

        try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
            Future<Integer> second = executor.submit(() -> complete(controller, 2, Operation.XLSX));
            Future<Integer> third = executor.submit(() -> complete(controller, 3, Operation.CSV));
            awaitQueueDepth(controller, 2);

            assertThrows(HeavyOperationBusyException.class,
                    () -> controller.acquire(4, Operation.IMPORT));

            active.succeed(10);
            assertThat(second.get(2, TimeUnit.SECONDS)).isEqualTo(2);
            assertThat(third.get(2, TimeUnit.SECONDS)).isEqualTo(3);
        }

        assertThat(controller.activeCount()).isZero();
        assertThat(controller.queuedCount()).isZero();
    }

    @Test
    void rejectsASecondOperationFromTheSameCompanyImmediately() {
        HeavyOperationAdmissionController controller = controller(Duration.ofSeconds(2));
        Lease active = controller.acquire(42, Operation.PDF);
        try {
            assertThrows(HeavyOperationBusyException.class,
                    () -> controller.acquire(42, Operation.XLSX));
        } finally {
            active.succeed(0);
        }
    }

    @Test
    void timesOutWaiterAndReleasesCompanyReservation() {
        HeavyOperationAdmissionController controller = controller(Duration.ofMillis(25));
        Lease active = controller.acquire(1, Operation.PDF);
        try {
            assertThrows(HeavyOperationBusyException.class,
                    () -> controller.acquire(2, Operation.IMPORT));
        } finally {
            active.succeed(0);
        }

        Lease retried = controller.acquire(2, Operation.IMPORT);
        retried.succeed(0);
    }

    @Test
    void streamingFailureReleasesPermitAndCompany() throws Exception {
        HeavyOperationAdmissionController controller = controller(Duration.ofMillis(25));
        var body = controller.stream(7, Operation.PDF, output -> {
            output.write(new byte[]{1, 2, 3});
            throw new IOException("client disconnected");
        });

        assertThrows(IOException.class, () -> body.writeTo(new ByteArrayOutputStream()));
        Lease retry = controller.acquire(7, Operation.PDF);
        retry.succeed(0);
    }

    private HeavyOperationAdmissionController controller(Duration wait) {
        return new HeavyOperationAdmissionController(true, 1, 2, wait, 15, 1,
                new SimpleMeterRegistry());
    }

    private int complete(HeavyOperationAdmissionController controller, int companyId, Operation operation) {
        Lease lease = controller.acquire(companyId, operation);
        lease.succeed(companyId * 10L);
        return companyId;
    }

    private void awaitQueueDepth(HeavyOperationAdmissionController controller, int expected)
            throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(1);
        while (controller.queuedCount() != expected && System.nanoTime() < deadline) {
            Thread.sleep(5);
        }
        assertThat(controller.queuedCount()).isEqualTo(expected);
    }
}
