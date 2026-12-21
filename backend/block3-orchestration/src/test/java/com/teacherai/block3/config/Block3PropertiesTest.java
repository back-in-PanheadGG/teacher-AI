package com.teacherai.block3.config;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class Block3PropertiesTest {

    @Test
    void repairAttemptsAreClampedToTaskBookRangeZeroToTwo() {
        Block3Properties properties = new Block3Properties();

        properties.setMaxRepairAttempts(3);
        assertThat(properties.getMaxRepairAttempts()).isEqualTo(2);

        properties.setMaxRepairAttempts(1);
        assertThat(properties.getMaxRepairAttempts()).isEqualTo(1);

        properties.setMaxRepairAttempts(-5);
        assertThat(properties.getMaxRepairAttempts()).isZero();
    }
}
