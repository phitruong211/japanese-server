package com.japaneselearning.japanese_learning_api;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class JapaneseLearningApiApplication {

	public static void main(String[] args) {
		SpringApplication.run(JapaneseLearningApiApplication.class, args);
	}

}
