/*
 * Copyright (C) 2011-2026 4th Line GmbH, Switzerland and others
 *
 * The contents of this file are subject to the terms of the
 * Common Development and Distribution License Version 1 or later
 * ("CDDL") (collectively, the "License"). You may not use this file
 * except in compliance with the License. See LICENSE.txt for more
 * information.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 *
 * SPDX-License-Identifier: CDDL-1.0
 */
package org.jupnp.control;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;

import org.jupnp.binding.annotations.AnnotationLocalServiceBinder;
import org.jupnp.binding.annotations.UpnpAction;
import org.jupnp.binding.annotations.UpnpInputArgument;
import org.jupnp.binding.annotations.UpnpOutputArgument;
import org.jupnp.binding.annotations.UpnpServiceId;
import org.jupnp.binding.annotations.UpnpServiceType;
import org.jupnp.binding.annotations.UpnpStateVariable;
import org.jupnp.binding.annotations.UpnpStateVariables;
import org.jupnp.data.SampleData;
import org.jupnp.model.meta.DeviceDetails;
import org.jupnp.model.meta.LocalDevice;
import org.jupnp.model.meta.LocalService;
import org.jupnp.model.profile.RemoteClientInfo;
import org.jupnp.model.types.UDADeviceType;

/**
 * @author Christian Bauer
 */
public class ActionSampleData {

    public static LocalDevice createTestDevice() throws Exception {
        return createTestDevice(LocalTestService.class);
    }

    public static LocalDevice createTestDevice(Class<?> clazz) throws Exception {
        return createTestDevice(SampleData.readService(new AnnotationLocalServiceBinder(), clazz));
    }

    public static LocalDevice createTestDevice(LocalService service) throws Exception {
        return new LocalDevice(SampleData.createLocalDeviceIdentity(), new UDADeviceType("BinaryLight", 1),
                new DeviceDetails("Example Binary Light"), service);
    }

    @org.jupnp.binding.annotations.UpnpService(serviceId = @UpnpServiceId("SwitchPower"), serviceType = @UpnpServiceType(value = "SwitchPower", version = 1))
    public static class LocalTestService {

        @UpnpStateVariable(sendEvents = false)
        private boolean target = false;

        @UpnpStateVariable
        private boolean status = false;

        @UpnpAction
        public void setTarget(@UpnpInputArgument(name = "NewTargetValue") boolean newTargetValue) {
            target = newTargetValue;
            status = newTargetValue;
        }

        @UpnpAction(out = @UpnpOutputArgument(name = "RetTargetValue"))
        public boolean getTarget() {
            return target;
        }

        @UpnpAction(name = "GetStatus", out = @UpnpOutputArgument(name = "ResultStatus", getterName = "getStatus"))
        public void dummyStatus() {
            // NOOP
        }

        public boolean getStatus() {
            return status;
        }
    }

    public static class LocalTestServiceThrowsException extends LocalTestService {
        @Override
        public void setTarget(@UpnpInputArgument(name = "NewTargetValue") boolean newTargetValue) {
            throw new RuntimeException("Something is wrong");
        }
    }

    public static class LocalTestServiceThrowsExceptionWithCause extends LocalTestService {
        @Override
        public void setTarget(@UpnpInputArgument(name = "NewTargetValue") boolean newTargetValue) {
            throw new IllegalStateException("Something is wrong", new IOException("Internal detail"));
        }
    }

    public static class LocalTestServiceThrowsCauseOnly extends LocalTestService {
        @Override
        public void setTarget(@UpnpInputArgument(name = "NewTargetValue") boolean newTargetValue) {
            throw new IllegalStateException(new IOException("Internal detail"));
        }
    }

    public static class LocalTestServiceThrowsError extends LocalTestService {
        @Override
        public void setTarget(@UpnpInputArgument(name = "NewTargetValue") boolean newTargetValue) {
            throw new AssertionError("Something is wrong", new IOException("Internal detail"));
        }
    }

    @UpnpStateVariables(@UpnpStateVariable(name = "Broken", sendEvents = false))
    public static class LocalTestServiceGetterThrowsCauseOnly extends LocalTestService {
        public String getBroken() {
            throw new IllegalStateException(new IOException("Internal detail"));
        }
    }

    public static class LocalTestServiceDelays extends LocalTestService {
        @Override
        public boolean getTarget() {
            try {
                Thread.sleep(50); // A small delay so they are really concurrent
            } catch (InterruptedException e) {
            }
            return super.getTarget();
        }
    }

    public static class LocalTestServiceExtended extends LocalTestService {

        @UpnpStateVariable
        String someValue;

        @UpnpAction
        public void setSomeValue(@UpnpInputArgument(name = "SomeValue", aliases = { "SomeValue1" }) String someValue) {
            this.someValue = someValue;
        }

        @UpnpAction(out = @UpnpOutputArgument(name = "SomeValue"))
        public String getSomeValue() {
            return someValue;
        }
    }

    @org.jupnp.binding.annotations.UpnpService(serviceId = @UpnpServiceId("Dimming"), serviceType = @UpnpServiceType(value = "Dimming", version = 1))
    public static class LocalTestServiceWithRestrictedValues {

        @UpnpStateVariable(defaultValue = "0", sendEvents = false, allowedValueMinimum = 0, allowedValueMaximum = 100)
        private int loadLevelTarget = 0;

        @UpnpStateVariable(defaultValue = "Normal", sendEvents = false, allowedValues = { "Normal", "Inverted" })
        private String mode = "Normal";

        @UpnpAction
        public void setLoadLevelTarget(@UpnpInputArgument(name = "NewLoadLevelTarget") int newLoadLevelTarget) {
            loadLevelTarget = newLoadLevelTarget;
        }

        @UpnpAction(out = @UpnpOutputArgument(name = "RetLoadLevelTarget"))
        public int getLoadLevelTarget() {
            return loadLevelTarget;
        }

        @UpnpAction
        public void setMode(@UpnpInputArgument(name = "NewMode") String newMode) {
            mode = newMode;
        }

        @UpnpAction
        public void setModeWithCustomFault(
                @UpnpInputArgument(name = "NewMode", stateVariable = "Mode", allowedValueErrorCode = 710) String newMode) {
            setMode(newMode);
        }

        @UpnpAction(out = @UpnpOutputArgument(name = "RetMode"))
        public String getMode() {
            return mode;
        }
    }

    @org.jupnp.binding.annotations.UpnpService(serviceId = @UpnpServiceId("SwitchPower"), serviceType = @UpnpServiceType(value = "SwitchPower", version = 1))
    public static class LocalTestServiceWithClientInfo {

        @UpnpStateVariable(sendEvents = false)
        private boolean target = false;

        @UpnpStateVariable
        private boolean status = false;

        @UpnpAction
        public void setTarget(@UpnpInputArgument(name = "NewTargetValue") boolean newTargetValue) {
            target = newTargetValue;
            status = newTargetValue;
        }

        @UpnpAction(out = @UpnpOutputArgument(name = "RetTargetValue"))
        public boolean getTarget(RemoteClientInfo clientInfo) {
            assertNotNull(clientInfo);
            assertEquals("10.0.0.1", clientInfo.getRemoteAddress().getHostAddress());
            assertEquals("10.0.0.2", clientInfo.getLocalAddress().getHostAddress());
            assertEquals("foo/bar", clientInfo.getRequestUserAgent());
            clientInfo.getExtraResponseHeaders().add("X-MY-HEADER", "foobar");
            return target;
        }

        @UpnpAction(name = "GetStatus", out = @UpnpOutputArgument(name = "ResultStatus", getterName = "getStatus"))
        public void dummyStatus() {
            // NOOP
        }

        public boolean getStatus() {
            return status;
        }
    }
}
