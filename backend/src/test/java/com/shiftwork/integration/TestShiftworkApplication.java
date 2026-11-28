package com.shiftwork.integration;

import com.shiftwork.ShiftworkApplication;
import org.springframework.boot.SpringApplication;

public class TestShiftworkApplication {

	public static void main(String[] args) {
		SpringApplication.from(ShiftworkApplication::main)
			.with(TestcontainersConfiguration.class)
			.run(args);
	}

}
