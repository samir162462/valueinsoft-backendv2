package com.example.valueinsoftbackend.Configuration;

import com.example.valueinsoftbackend.Controller.ClientController;
import com.example.valueinsoftbackend.Controller.SupplierController;
import com.example.valueinsoftbackend.Controller.posController.OrderController;
import com.example.valueinsoftbackend.Controller.posController.ShiftController;
import org.junit.jupiter.api.Test;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.web.bind.annotation.RequestMapping;

import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Method;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.Arrays;
import java.util.Collection;
import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;

class HighVolumeCollectionEndpointContractTest {

    private static final Set<Class<?>> HIGH_VOLUME_CONTROLLERS = Set.of(
            OrderController.class,
            ClientController.class,
            SupplierController.class,
            ShiftController.class);

    @Test
    void newRawCollectionEndpointsRequireAnExplicitApprovedException() {
        Set<String> actual = new TreeSet<>();
        for (Class<?> controller : HIGH_VOLUME_CONTROLLERS) {
            Arrays.stream(controller.getDeclaredMethods())
                    .filter(this::isRequestMapping)
                    .filter(method -> containsCollection(method.getGenericReturnType()))
                    .map(method -> controller.getSimpleName() + "#" + method.getName())
                    .forEach(actual::add);
        }

        assertEquals(approvedLegacyExceptions(), actual,
                "A high-volume controller added/removed a raw collection endpoint. "
                        + "Use a bounded page DTO or update the reviewed exception set with justification.");
    }

    private boolean isRequestMapping(Method method) {
        return AnnotatedElementUtils.hasAnnotation(method, RequestMapping.class);
    }

    /**
     * Reviewed compatibility endpoints. Each entry must be removed when its
     * bounded V2/page replacement completes; additions require code review.
     */
    private Set<String> approvedLegacyExceptions() {
        return new TreeSet<>(Set.of(
                "ClientController#getClientByPhone",
                "ClientController#getClientsByName",
                "ClientController#getClientsByYear",
                "ClientController#getLastClients",
                "OrderController#getOrdersByClientId",
                "OrderController#getProducts",
                "OrderController#ordersDetailsByOrderId",
                "ShiftController#getBranchShifts",
                "ShiftController#getShiftEvents",
                "ShiftController#shiftOrdersById",
                "ShiftController#shiftsByBranchId",
                "SupplierController#getSupplierBProduct",
                "SupplierController#getSupplierSales",
                "SupplierController#getsuppliers"));
    }

    private boolean containsCollection(Type type) {
        if (type instanceof Class<?> raw) {
            return raw.isArray()
                    || Collection.class.isAssignableFrom(raw);
        }
        if (type instanceof GenericArrayType) {
            return true;
        }
        if (type instanceof ParameterizedType parameterized) {
            Type rawType = parameterized.getRawType();
            if (rawType instanceof Class<?> raw && Collection.class.isAssignableFrom(raw)) {
                return true;
            }
            return Arrays.stream(parameterized.getActualTypeArguments()).anyMatch(this::containsCollection);
        }
        return false;
    }
}
