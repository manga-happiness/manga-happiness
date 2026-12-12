.DEFAULT_GOAL := up-build

BUILD_PROJECT ?= manga-happiness-build
DEV_PROJECT ?= manga-happiness-dev

ENVIRONMENTS := build dev
ACTIONS := up down delete recreate logs ps

PROJECT_build = $(BUILD_PROJECT)
PROJECT_dev = $(DEV_PROJECT)

COMPOSE = docker compose -p $(PROJECT_$*) -f docker-compose-$*.yml --env-file dev.env

.PHONY: $(foreach action,$(ACTIONS),$(addprefix $(action)-,$(ENVIRONMENTS)))

$(addprefix up-,$(ENVIRONMENTS)): up-%:
	$(COMPOSE) up -d

$(addprefix down-,$(ENVIRONMENTS)): down-%:
	$(COMPOSE) down

$(addprefix delete-,$(ENVIRONMENTS)): delete-%:
	$(COMPOSE) down --volumes

$(addprefix recreate-,$(ENVIRONMENTS)): recreate-%:
	$(COMPOSE) down --volumes
	$(COMPOSE) up -d

$(addprefix logs-,$(ENVIRONMENTS)): logs-%:
	$(COMPOSE) logs -f

$(addprefix ps-,$(ENVIRONMENTS)): ps-%:
	$(COMPOSE) ps

.PHONY: run-extractor
run-extractor:
	node packages/extractor-runner/dist/composition/main.js
