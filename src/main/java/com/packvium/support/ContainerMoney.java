package com.packvium.support;

import java.math.BigInteger;
import java.util.Optional;

/**
 * One container type as the request's money ceiling reads it: how many may open (none stated is no
 * cap), the dearest box it can be, and the dearest charge one of it can be billed, fuel surcharge
 * included.
 */
record ContainerMoney(Optional<Long> quantity, BigInteger cost, BigInteger landed) {
}
