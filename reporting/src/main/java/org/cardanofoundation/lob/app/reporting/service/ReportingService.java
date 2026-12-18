package org.cardanofoundation.lob.app.reporting.service;

import static org.cardanofoundation.lob.app.reporting.model.enums.ReportMode.SYSTEM;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import io.vavr.control.Either;

import org.cardanofoundation.lob.app.accounting_reporting_core.repository.AccountCodeTotal;
import org.cardanofoundation.lob.app.accounting_reporting_core.repository.TransactionItemRepository;
import org.cardanofoundation.lob.app.blockchain_common.domain.LedgerDispatchStatus;
import org.cardanofoundation.lob.app.blockchain_common.domain.attestation.AttestationView;
import org.cardanofoundation.lob.app.organisation.domain.entity.ChartOfAccount;
import org.cardanofoundation.lob.app.reporting.dto.ReportDto;
import org.cardanofoundation.lob.app.reporting.dto.ReportFieldDto;
import org.cardanofoundation.lob.app.reporting.dto.ReportGenerateRequest;
import org.cardanofoundation.lob.app.reporting.dto.ReportIdRequest;
import org.cardanofoundation.lob.app.reporting.dto.ReportListResponseDto;
import org.cardanofoundation.lob.app.reporting.dto.ReportResponseDto;
import org.cardanofoundation.lob.app.reporting.dto.ReportResponseStatisticView;
import org.cardanofoundation.lob.app.reporting.dto.events.PublishReportEvent;
import org.cardanofoundation.lob.app.reporting.mapper.ReportMapper;
import org.cardanofoundation.lob.app.reporting.model.entity.ReportEntity;
import org.cardanofoundation.lob.app.reporting.model.entity.ReportFieldEntity;
import org.cardanofoundation.lob.app.reporting.model.entity.ReportTemplateEntity;
import org.cardanofoundation.lob.app.reporting.model.entity.ReportTemplateFieldEntity;
import org.cardanofoundation.lob.app.reporting.model.entity.ReportTemplateValidationRuleEntity;
import org.cardanofoundation.lob.app.reporting.model.entity.ValidationRuleTermEntity;
import org.cardanofoundation.lob.app.reporting.model.enums.DataMode;
import org.cardanofoundation.lob.app.reporting.model.enums.IntervalType;
import org.cardanofoundation.lob.app.reporting.model.enums.ReportTemplateType;
import org.cardanofoundation.lob.app.reporting.model.enums.TermSide;
import org.cardanofoundation.lob.app.reporting.repository.ReportTemplateRepository;
import org.cardanofoundation.lob.app.reporting.repository.ReportingRepository;
import org.cardanofoundation.lob.app.reporting.service.attestation.ReportAttestationPolicyGuard;
import org.cardanofoundation.lob.app.reporting.service.attestation.ReportAttestationViewService;
import org.cardanofoundation.lob.app.reporting.service.attestation.ReportPublishingLockGuard;
import org.cardanofoundation.lob.app.reporting.util.Constants;
import org.cardanofoundation.lob.app.reporting.util.Helper;
import org.cardanofoundation.lob.app.support.security.AuthenticationUserService;

@Service
@RequiredArgsConstructor
@Slf4j
@Transactional
public class ReportingService {

    private final ReportingRepository reportRepository;
    private final ReportTemplateRepository reportTemplateRepository;
    private final ReportMapper reportMapper;
    private final TransactionItemRepository transactionItemRepository;
    private final AuthenticationUserService authenticationUserService;
    private final ApplicationEventPublisher applicationEventPublisher;
    private final ReportPublishingLockGuard reportPublishingLockGuard;
    private final ReportAttestationPolicyGuard reportAttestationPolicyGuard;
    private final ReportAttestationViewService reportAttestationViewService;

    public ReportResponseDto create(ReportDto dto) {
        log.info("Creating report: {}", dto.getName());

        // Validate dataMode is provided and valid
        DataMode dataMode = validateAndParseDataMode(dto.getDataMode());
        if (dataMode == null) {
            return ReportResponseDto.builder().error(Optional.of(Helper.buildDataModeError(dto.getDataMode()))).build();
        }

        // Validate report template exists and organization matches
        Either<ProblemDetail, ReportTemplateEntity> templateResult = validateTemplate(dto.getReportTemplateId(), dto.getOrganisationId());
        if (templateResult.isLeft()) {
            return ReportResponseDto.builder().error(Optional.of(templateResult.getLeft())).build();
        }
        ReportTemplateEntity template = templateResult.get();
        if (dataMode != template.getDataMode()) {
            ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Data mode of the report (" + dataMode.name() + ") does not match the template's data mode (" + template.getDataMode().name() + ")");
            problem.setTitle("DATA_MODE_MISMATCH");
            return ReportResponseDto.builder().error(Optional.of(problem)).build();
        }

        // Check if template is active
        if (!template.isActive()) {
            ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Report template with ID %s is inactive and cannot be used to create reports".formatted(dto.getReportTemplateId()));
            problem.setTitle("TEMPLATE_INACTIVE");
            return ReportResponseDto.builder().error(Optional.of(problem)).build();
        }

        // Validating Time in DTO
        Either<ProblemDetail, Void> timeValidation = validateTimeInDto(dto.getYear(), dto.getPeriod(), dto.getIntervalType());
        if (timeValidation.isLeft()) {
            return ReportResponseDto.builder().error(Optional.of(timeValidation.getLeft())).build();
        }
        if (dataMode == DataMode.SYSTEM && dto.getFields() != null && !dto.getFields().isEmpty()) {
            ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Fields should not be provided when dataMode is SYSTEM");
            problem.setTitle("FIELDS_NOT_ALLOWED");
            return ReportResponseDto.builder().error(Optional.of(problem)).build();
        }

        // Handle field generation based on data mode
        Either<ProblemDetail, List<ReportFieldDto>> fieldsResult = generateOrValidateFields(dto, dataMode, template);
        if (fieldsResult.isLeft()) {
            return ReportResponseDto.builder().error(Optional.of(fieldsResult.getLeft())).build();
        }
        List<ReportFieldDto> fields = fieldsResult.get();

        // Update dto with generated or validated fields
        ReportDto reportDtoWithFields = buildReportDtoWithFields(dto, fields);

        // Check if a report already exists for the same template, interval, year, and period
        ReportEntity existingReport = findExistingReport(dto);

        ReportEntity entity = reportMapper.toEntity(reportDtoWithFields, existingReport, template);
        // Resetting rejection in case it was rejected
        entity.setRejected(false);
        entity.setRejectedBy(null);

        // Handle versioning: if overwriting a published report, increment version
        handleVersioning(entity, dto, existingReport);

        List<ReportTemplateValidationRuleEntity> notPassedValidationRules = findNotPassedValidationRules(entity);
        if (!notPassedValidationRules.isEmpty()) {
            entity.setFailedValidationRules(notPassedValidationRules);
            entity.setReadyToPublish(false);
        } else {
            entity.setFailedValidationRules(new ArrayList<>());
            entity.setReadyToPublish(true);
        }

        entity = reportRepository.save(entity);
        return reportMapper.toResponseDto(entity);
    }

    private List<ReportTemplateValidationRuleEntity> findNotPassedValidationRules(ReportEntity entity) {
        ReportTemplateEntity reportTemplate = entity.getReportTemplate();
        List<ReportTemplateValidationRuleEntity> validationRules = reportTemplate.getValidationRules();
        List<ReportTemplateValidationRuleEntity> failedRules = new ArrayList<>();
        for (ReportTemplateValidationRuleEntity rule : validationRules) {
            // Skip inactive validation rules
            if (!rule.isActive()) {
                continue;
            }

            List<ValidationRuleTermEntity> allTerms = rule.getTerms();
            List<ValidationRuleTermEntity> leftSide = allTerms.stream().filter(ruleTerm -> ruleTerm.getSide().equals(TermSide.LEFT)).toList();
            BigDecimal leftValue = getValueFromValidationRuleTerms(entity, leftSide);
            List<ValidationRuleTermEntity> rightSide = allTerms.stream().filter(ruleTerm -> ruleTerm.getSide().equals(TermSide.RIGHT)).toList();
            BigDecimal rightValue = getValueFromValidationRuleTerms(entity, rightSide);

            int cmp = leftValue.compareTo(rightValue);

            switch (rule.getOperator()) {
                case EQUAL -> {
                    if (cmp != 0) failedRules.add(rule);
                }
                case GREATER_THAN_OR_EQUAL -> {
                    if (cmp < 0) failedRules.add(rule);
                }
                case LESS_THAN_OR_EQUAL -> {
                    if (cmp > 0) failedRules.add(rule);
                }
            }

        }
        return failedRules;
    }

    private BigDecimal getValueFromValidationRuleTerms(ReportEntity entity, List<ValidationRuleTermEntity> terms) {
        BigDecimal result = BigDecimal.ZERO;
        terms = terms.stream().sorted(Comparator.comparingInt(ValidationRuleTermEntity::getTermOrder)).toList();
        for (ValidationRuleTermEntity term : terms) {
            BigDecimal fieldValue = findFieldValueRecursively(entity.getFields(), term.getField().getId());
            switch (term.getOperation()) {
                case ADD -> result = result.add(Optional.ofNullable(fieldValue).orElse(BigDecimal.ZERO));
                case SUBTRACT -> result = result.subtract(Optional.ofNullable(fieldValue).orElse(BigDecimal.ZERO));
            }
        }
        return result;
    }

    private BigDecimal findFieldValueRecursively(List<ReportFieldEntity> fields, Long templateFieldId) {
        for (ReportFieldEntity field : fields) {

            if (field.getFieldTemplate().getId().equals(templateFieldId)) {
                return field.getValue() != null
                        ? field.getValue()
                        : BigDecimal.ZERO;
            }

            if (field.getChildFields() != null && !field.getChildFields().isEmpty()) {
                BigDecimal childValue =
                        findFieldValueRecursively(field.getChildFields(), templateFieldId);

                if (childValue != null) {
                    return childValue;
                }
            }
        }

        return null; // ← important
    }

    /**
     * This function validates the time-related fields in the ReportDto.
     * It checks if intervalTypeStr is a valid Enum object and if period and year are within acceptable ranges.
     *
     * @return Either a ReportResponseDto with error details if validation fails, or Void if validation passes.
     */
    private Either<ProblemDetail, Void> validateTimeInDto(short year, short period, String intervalTypeStr) {
        IntervalType intervalType;
        try {
            intervalType = IntervalType.valueOf(intervalTypeStr);
        } catch (IllegalArgumentException e) {
            ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Interval type must be one of: MONTH, QUARTER, YEAR");
            problem.setTitle("INVALID_INTERVAL_TYPE");
            return Either.left(problem);
        }
        LocalDate now = LocalDate.now();
        if (year > now.getYear()) {
            ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Report year cannot be in the future");
            problem.setTitle(Constants.REPORT_IN_FUTURE);
            return Either.left(problem);
        }
        if(intervalType == IntervalType.YEAR) {
            if (period != 1) {
                ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Report period must be 1 for yearly reports");
                problem.setTitle(Constants.INVALID_PERIOD);
                return Either.left(problem);
            }
        }
        if (intervalType == IntervalType.MONTH) {
            if (period < 1 || period > 12) {
                ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Report month must be between 1 and 12");
                problem.setTitle(Constants.INVALID_PERIOD);
                return Either.left(problem);
            }
            if (year == now.getYear() && period > now.getMonthValue() - 1) {
                ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Report month cannot be in the future");
                problem.setTitle(Constants.REPORT_IN_FUTURE);
                return Either.left(problem);
            }
        }
        if (intervalType == IntervalType.QUARTER) {
            if (period < 1 || period > 4) {
                ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Report quarter must be between 1 and 4");
                problem.setTitle(Constants.INVALID_PERIOD);
                return Either.left(problem);
            }
            if (year == now.getYear()) {
                int currentQuarter = (now.getMonthValue() - 1) / 3;
                if (period > currentQuarter) {
                    ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Report quarter cannot be in the future");
                    problem.setTitle(Constants.REPORT_IN_FUTURE);
                    return Either.left(problem);
                }
            }
        }
        return Either.right(null);
    }

    @Transactional(readOnly = true)
    public Either<ProblemDetail, ReportResponseDto> generate(ReportGenerateRequest request) {
        log.info("Generating report preview for template: {}, org: {}, interval: {}, year: {}, period: {}",
                request.getReportTemplateId(), request.getOrganisationId(),
                request.getIntervalType(), request.getYear(), request.getPeriod());

        // Validate report template exists and organization matches
        Either<ProblemDetail, ReportTemplateEntity> templateResult = validateTemplate(request.getReportTemplateId(), request.getOrganisationId());
        if (templateResult.isLeft()) {
            return Either.left(templateResult.getLeft());
        }
        ReportTemplateEntity template = templateResult.get();

        // Check if template is active
        if (!template.isActive()) {
            ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Report template with ID %s is inactive and cannot be used to generate reports".formatted(request.getReportTemplateId()));
            problem.setTitle("TEMPLATE_INACTIVE");
            return Either.left(problem);
        }

        // Validating Time in DTO
        Either<ProblemDetail, Void> timeValidation = validateTimeInDto(request.getYear(), request.getPeriod(), request.getIntervalType());
        if (timeValidation.isLeft()) {
            return Either.left(timeValidation.getLeft());
        }
        // Calculate date range and generate fields
        IntervalType intervalType = IntervalType.valueOf(request.getIntervalType());
        Short periodValue = request.getPeriod();
        short period = (periodValue != null) ? periodValue : (short) 1;
        LocalDate startDate = getReportStartDate(intervalType, period, request.getYear());
        LocalDate endDate = getReportEndDate(intervalType, startDate);

        Map<DateRange, Map<String, BigDecimal>> accountCodesTotalsRange =
                fetchAccountCodesTotalsRange(template.getOrganisationId(), template.getFields(), startDate, endDate, request.isPreview());
        List<ReportFieldDto> fields = fillFieldsFromTemplate(template.getFields(), startDate, endDate, accountCodesTotalsRange);

        // Generate report name
        String reportName = generateReportName(template.getName(), request.getIntervalType(), request.getYear(), request.getPeriod());

        // Create report DTO for preview (not saved)
        ReportDto reportDto = ReportDto.builder()
                .reportTemplateId(request.getReportTemplateId())
                .name(reportName)
                .intervalType(request.getIntervalType())
                .year(request.getYear())
                .period(request.getPeriod())
                .dataMode(SYSTEM.name())
                .fields(fields)
                .build();
        reportDto.setOrganisationId(request.getOrganisationId());

        // Map to entity without saving to get the response structure
        ReportEntity previewEntity = reportMapper.toEntity(reportDto, null, template);

        // Return the preview without saving
        return Either.right(reportMapper.toResponseDto(previewEntity));
    }

    private DataMode validateAndParseDataMode(String dataModeStr) {
        if (dataModeStr == null || dataModeStr.isBlank()) {
            return null;
        }
        try {
            return DataMode.valueOf(dataModeStr.toUpperCase());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private Either<ProblemDetail, ReportTemplateEntity> validateTemplate(String templateId, String organisationId) {
        // A template of another organisation is not found, like any other record looked up by id and organisation
        Optional<ReportTemplateEntity> templateOpt = reportTemplateRepository.findByOrganisationIdAndId(organisationId, templateId);
        if (templateOpt.isEmpty()) {
            ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, "Report template with ID %s does not exist".formatted(templateId));
            problem.setTitle("REPORT_TEMPLATE_NOT_FOUND");
            return Either.left(problem);
        }

        return Either.right(templateOpt.get());
    }

    private Either<ProblemDetail, List<ReportFieldDto>> generateOrValidateFields(ReportDto dto, DataMode
            dataMode, ReportTemplateEntity template) {
        if (dataMode == DataMode.SYSTEM) {
            return generateFieldsForReport(dto, template);
        } else {
            return validateUserFields(dto.getFields(), template);
        }
    }

    private Either<ProblemDetail, List<ReportFieldDto>> generateFieldsForReport(ReportDto dto, ReportTemplateEntity
            template) {
        IntervalType intervalType = IntervalType.valueOf(dto.getIntervalType());
        Short periodValue = dto.getPeriod();
        short period = (periodValue != null) ? periodValue : (short) 1;
        LocalDate startDate = getReportStartDate(intervalType, period, dto.getYear());
        LocalDate endDate = getReportEndDate(intervalType, startDate);

        Map<DateRange, Map<String, BigDecimal>> accountCodesTotalsRange =
                fetchAccountCodesTotalsRange(template.getOrganisationId(), template.getFields(), startDate, endDate, false);
        List<ReportFieldDto> fields = fillFieldsFromTemplate(template.getFields(), startDate, endDate, accountCodesTotalsRange);
        return Either.right(fields);
    }

    private Either<ProblemDetail, List<ReportFieldDto>> validateUserFields
            (List<ReportFieldDto> fields, ReportTemplateEntity template) {
        if (fields == null || fields.isEmpty()) {
            ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "USER reports must have fields specified.");
            problem.setTitle(Constants.MISSING_REQUIRED_FIELDS);
            return Either.left(problem);
        }

        // Validate template fields exist
        Either<ProblemDetail, Void> fieldValidation = validateTemplateFields(fields, template.getFields());
        if (fieldValidation.isLeft()) {
            return Either.left(fieldValidation.getLeft());
        }

        return Either.right(fields);
    }

    private ReportDto buildReportDtoWithFields(ReportDto dto, List<ReportFieldDto> fields) {
        ReportDto reportDto = ReportDto.builder()
                .reportTemplateId(dto.getReportTemplateId())
                .name(dto.getName())
                .intervalType(dto.getIntervalType())
                .period(dto.getPeriod())
                .year(dto.getYear())
                .dataMode(dto.getDataMode())
                .fields(fields)
                .build();
        reportDto.setOrganisationId(dto.getOrganisationId());
        return reportDto;
    }

    private ReportEntity findExistingReport(ReportDto dto) {
        if (dto.getIntervalType() == null || dto.getYear() == null || dto.getPeriod() == null) {
            return null;
        }

        IntervalType intervalType = IntervalType.valueOf(dto.getIntervalType());
        Optional<ReportEntity> existingReportOpt = reportRepository.findLatestByTemplateAndPeriod(
                dto.getOrganisationId(),
                dto.getReportTemplateId(),
                intervalType,
                dto.getYear(),
                dto.getPeriod()
        );

        if (existingReportOpt.isEmpty()) {
            return null;
        }

        ReportEntity existingReport = existingReportOpt.get();

        // If the existing report is already published, create a new version
        if (existingReport.isLedgerDispatchApproved()) {
            log.info("Existing report is published, creating new version {} -> {}",
                    existingReport.getVer(), existingReport.getVer() + 1);
            return null; // Will create new entity with incremented version
        }

        log.info("Overwriting existing unpublished report with ID: {}", existingReport.getId());
        return existingReport;
    }

    private void handleVersioning(ReportEntity entity, ReportDto dto, ReportEntity existingReport) {
        if (existingReport != null || dto.getIntervalType() == null || dto.getYear() == null || dto.getPeriod() == null) {
            return;
        }

        IntervalType intervalType = IntervalType.valueOf(dto.getIntervalType());
        Optional<ReportEntity> latestPublishedOpt = reportRepository.findLatestByTemplateAndPeriod(
                dto.getOrganisationId(),
                dto.getReportTemplateId(),
                intervalType,
                dto.getYear(),
                dto.getPeriod()
        );

        if (latestPublishedOpt.isPresent() && latestPublishedOpt.get().isLedgerDispatchApproved()) {
            entity.setVer(latestPublishedOpt.get().getVer() + 1);
        }
    }

    private String generateReportName(String templateName, String intervalType, Short year, Short period) {
        return String.format("%s - %s %d%s",
                templateName,
                intervalType,
                year,
                period != null ? " Period " + period : "");
    }

    /**
     * Validates template fields recursively.
     * Checks:
     * 1. All field IDs exist in the template at the correct hierarchy level
     * 2. Fields with children must NOT have a value set
     * 3. Field hierarchy matches template hierarchy
     */
    private Either<ProblemDetail, Void> validateTemplateFields(List<ReportFieldDto> columns, List<ReportTemplateFieldEntity> templateColumns) {
        if (columns == null || columns.isEmpty()) {
            return Either.right(null);
        }

        return validateTemplateFieldsRecursive(columns, templateColumns, "");
    }

    /**
     * Recursively validates report fields against template fields.
     *
     * @param reportFields   The report fields to validate
     * @param templateFields The template fields to validate against
     * @param pathPrefix     Path prefix for error messages (e.g., "Income.Revenue")
     * @return Either a Problem if validation fails, or void on success
     */
    private Either<ProblemDetail, Void> validateTemplateFieldsRecursive(
            List<ReportFieldDto> reportFields,
            List<ReportTemplateFieldEntity> templateFields,
            String pathPrefix) {

        if (reportFields == null || reportFields.isEmpty()) {
            return Either.right(null);
        }

        // Create a map of template fields for quick lookup
        Map<Long, ReportTemplateFieldEntity> templateFieldMap = templateFields.stream()
                .collect(Collectors.toMap(ReportTemplateFieldEntity::getId, field -> field));

        for (ReportFieldDto reportField : reportFields) {
            // Check if template field ID is provided
            if (reportField.getTemplateFieldId() == null) {
                ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Report field at path '" + pathPrefix + "' is missing template field ID");
                problem.setTitle(Constants.MISSING_TEMPLATE_ID);
                return Either.left(problem);
            }

            // Check if template field exists at this level
            ReportTemplateFieldEntity templateField = templateFieldMap.get(reportField.getTemplateFieldId());
            if (templateField == null) {
                ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Template field with ID " + reportField.getTemplateFieldId() +
                        " does not exist at path '" + pathPrefix + "'");
                problem.setTitle(Constants.INVALID_TEMPLATE_FIELD_ID);
                return Either.left(problem);
            }

            String currentPath = pathPrefix.isEmpty() ? templateField.getName() : pathPrefix + "." + templateField.getName();

            // Check if field has children
            boolean hasChildren = templateField.getChildFields() != null && !templateField.getChildFields().isEmpty();

            // Validate: fields with children must NOT have a value
            if (hasChildren && reportField.getValue() != null) {
                ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Field '%s' has child fields and must not have a value set. Only leaf fields (fields without children) can have values.".formatted(currentPath));
                problem.setTitle(Constants.INVALID_FIELD_VALUE);
                return Either.left(problem);
            }

            // Recursively validate child fields
            if (hasChildren) {
                List<ReportTemplateFieldEntity> templateChildFields = templateField.getChildFields();

                if (templateChildFields == null || templateChildFields.isEmpty()) {
                    ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Field '" + currentPath + "' has child fields in the report, " +
                            "but the template field has no children defined");
                    problem.setTitle(Constants.INVALID_FIELD_STRUCTURE);
                    return Either.left(problem);
                }

                Either<ProblemDetail, Void> childValidation = validateTemplateFieldsRecursive(
                        reportField.getChildFields(),
                        templateChildFields,
                        currentPath
                );

                if (childValidation.isLeft()) {
                    return childValidation;
                }
            }
        }

        return Either.right(null);
    }

    @Transactional(readOnly = true)
    public Optional<ReportResponseDto> findByOrganisationIdAndId(String organisationId, String id) {
        return reportRepository.findByOrganisationIdAndId(organisationId, id)
                .map(report -> {
                    ReportResponseDto dto = reportMapper.toResponseDto(report);
                    dto.setAttestation(reportAttestationViewService.details(organisationId, report));
                    return dto;
                });
    }

    /** LOB-2534: each report with its attestation summary, looked up for the whole page at once. */
    private List<ReportResponseDto> withAttestation(String organisationId, List<ReportEntity> reports) {
        Map<String, AttestationView> attestations = reportAttestationViewService.summaries(organisationId, reports);

        return reports.stream().map(report -> {
            ReportResponseDto dto = reportMapper.toResponseDto(report);
            dto.setAttestation(attestations.get(report.getId()));
            return dto;
        }).toList();
    }

    @Transactional(readOnly = true)
    public List<ReportResponseDto> findByOrganisationId(String organisationId) {
        return reportRepository.findByOrganisationId(organisationId).stream()
                .map(reportMapper::toResponseDto)
                .toList();
    }

    @Transactional(readOnly = true)
    public List<ReportResponseDto> findByReportTemplateId(String reportTemplateId) {
        return reportRepository.findByReportTemplateId(reportTemplateId).stream()
                .map(reportMapper::toResponseDto)
                .toList();
    }

    @Transactional(readOnly = true)
    public ReportListResponseDto findAll(String organisationId,
                                         List<Short> years,
                                         List<IntervalType> intervalTypes,
                                         List<Short> periods,
                                         LedgerDispatchStatus ledgerStatus,
                                         List<ReportTemplateType> reportTypes,
                                         List<String> reportTemplateIds,
                                         String txHash,
                                         Boolean isReadyToPublish,
                                         Boolean ledgerDispatchApproved,
                                         Pageable pageable) {
        Page<ReportEntity> allFilteredReports = reportRepository.findAll(organisationId, null, years, intervalTypes, periods, ledgerStatus, reportTypes, reportTemplateIds, txHash, isReadyToPublish, ledgerDispatchApproved, pageable);
        ReportResponseStatisticView statistics = reportRepository.findStatistics(organisationId);
        return ReportListResponseDto.builder()
                .reports(withAttestation(organisationId, allFilteredReports.getContent()))
                .total(allFilteredReports.getTotalElements())
                .totalPages(allFilteredReports.getTotalPages())
                .page(pageable.getPageNumber())
                .size(pageable.getPageSize())
                .reportStatistics(statistics)
                .build();
    }

    public Either<ProblemDetail, Void> delete(String organisationId, String id) {
        log.info("Deleting report id: {}", id);

        Optional<ReportEntity> reportOpt = reportRepository.findByOrganisationIdAndId(organisationId, id);
        if (reportOpt.isEmpty()) {
            ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, Constants.REPORT_WITH_ID_S_DOES_NOT_EXIST.formatted(id));
            problem.setTitle(Constants.REPORT_NOT_FOUND);
            return Either.left(problem);
        }

        ReportEntity report = reportOpt.get();

        // Check if report is already published
        if (report.isLedgerDispatchApproved()) {
            ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Cannot delete report with ID %s because it has already been published".formatted(id));
            problem.setTitle(Constants.REPORT_ALREADY_PUBLISHED);
            return Either.left(problem);
        }
        Optional<ProblemDetail> lockedForAttestation = reportPublishingLockGuard.checkNotLocked(id);
        if (lockedForAttestation.isPresent()) {
            return Either.left(lockedForAttestation.get());
        }
        reportRepository.deleteById(id);
        return Either.right(null);
    }

    private List<ReportFieldDto> fillFieldsFromTemplate(
            List<ReportTemplateFieldEntity> templateFields, LocalDate startDate, LocalDate endDate,
            Map<DateRange, Map<String, BigDecimal>> accountCodesTotalsRange) {
        if (templateFields == null) {
            return null;
        }

        return templateFields.stream()
                .filter(field -> field.getParentField() == null) // Only top-level fields
                .map(field -> fillTemplateFieldRecursively(field, startDate, endDate, accountCodesTotalsRange))
                .toList();
    }

    private ReportFieldDto fillTemplateFieldRecursively(ReportTemplateFieldEntity templateField, LocalDate
            startDate, LocalDate endDate,
            Map<DateRange, Map<String, BigDecimal>> accountCodesTotalsRange) {
        List<ReportFieldDto> childColumns = null;

        if (templateField.getChildFields() != null && !templateField.getChildFields().isEmpty()) {
            // Has children - recursively fill child fields
            childColumns = templateField.getChildFields().stream()
                    .map(child -> fillTemplateFieldRecursively(child, startDate, endDate, accountCodesTotalsRange))
                    .toList();
        }

        // Calculate value based on mapping types (if no children or if it's an accumulated field)
        BigDecimal value = null;
        if (templateField.getMappingAccounts() != null && !templateField.getMappingAccounts().isEmpty()) {
            value = calculateFieldValue(templateField, startDate, endDate, accountCodesTotalsRange);
        }

        return ReportFieldDto.builder()
                .templateFieldId(templateField.getId())
                .templateFieldName(templateField.getName())
                .value(value)
                .childFields(childColumns)
                .build();
    }

    private BigDecimal calculateFieldValue(ReportTemplateFieldEntity field, LocalDate startDate, LocalDate endDate,
            Map<DateRange, Map<String, BigDecimal>> accountCodesTotalsRange) {

        LocalDate effectiveStartDate = getEffectiveStartDate(field, startDate);
        LocalDate effectiveEndDate = getEffectiveEndDate(field, startDate, endDate);
        BigDecimal totalAmount = BigDecimal.ZERO;

        // Get all chart of accounts mapped to this field's subtypes
        if (field.getMappingAccounts() != null && !field.getMappingAccounts().isEmpty()) {
            Set<ChartOfAccount> chartOfAccounts = field.getMappingAccounts();
            totalAmount = addOpeningBalances(chartOfAccounts, effectiveStartDate, effectiveEndDate, totalAmount);
            // Get account codes for transaction lookup
            List<String> accountCodes = chartOfAccounts.stream()
                    .map(coa -> coa.getId().getCustomerCode())
                    .toList();

            if (!accountCodes.isEmpty()) {
                // Look up pre-aggregated transaction-item totals for the effective date range
                DateRange range = new DateRange(effectiveStartDate, effectiveEndDate);
                Map<String, BigDecimal> accountTotals = accountCodesTotalsRange.getOrDefault(range, Map.of());

                for (String accountCode : accountCodes) {
                    BigDecimal accountTotal = accountTotals.get(accountCode);
                    if (accountTotal != null) {
                        totalAmount = totalAmount.add(accountTotal);
                    }
                }
            }
        }

        // Apply negation if configured
        if (field.isNegated()) {
            totalAmount = totalAmount.negate();
        }

        return totalAmount.stripTrailingZeros();
    }

    private Map<DateRange, Map<String, BigDecimal>> fetchAccountCodesTotalsRange(
            String organisationId,
            List<ReportTemplateFieldEntity> templateFields,
            LocalDate reportStartDate,
            LocalDate reportEndDate,
            boolean preview
    ) {
        Map<DateRange, Set<String>> dateRangeToAccountCodes = new HashMap<>();
        for (ReportTemplateFieldEntity field : templateFields) {
            collectAccountCodesByDateRange(field, reportStartDate, reportEndDate, dateRangeToAccountCodes);
        }

        Map<DateRange, Map<String, BigDecimal>> result = new HashMap<>();
        for (Map.Entry<DateRange, Set<String>> entry : dateRangeToAccountCodes.entrySet()) {
            List<String> accountCodes = new ArrayList<>(entry.getValue());
            if (!accountCodes.isEmpty()) {
                result.put(entry.getKey(), fetchTotalsForDateRange(organisationId, entry.getKey(), accountCodes, preview));
            }
        }
        return result;
    }

    private Map<String, BigDecimal> fetchTotalsForDateRange(String organisationId, DateRange range, List<String> accountCodes, boolean preview) {
        List<AccountCodeTotal> debitRows = preview
                ? transactionItemRepository.aggregatePreviewTransactionItemsDebitByAccountCodeAndDateRange(
                        organisationId, accountCodes, range.startDate(), range.endDate())
                : transactionItemRepository.aggregateTransactionItemsDebitByAccountCodeAndDateRange(
                        organisationId, accountCodes, range.startDate(), range.endDate());

        List<AccountCodeTotal> creditRows = preview
                ? transactionItemRepository.aggregatePreviewTransactionItemsCreditByAccountCodeAndDateRange(
                        organisationId, accountCodes, range.startDate(), range.endDate())
                : transactionItemRepository.aggregateTransactionItemsCreditByAccountCodeAndDateRange(
                        organisationId, accountCodes, range.startDate(), range.endDate());

        Map<String, BigDecimal> totals = new HashMap<>();
        for (AccountCodeTotal row : debitRows) {
            totals.put(row.accountCode(), row.totalAmount());
        }
        for (AccountCodeTotal row : creditRows) {
            totals.merge(row.accountCode(), row.totalAmount(), BigDecimal::add);
        }
        return totals;
    }

    private void collectAccountCodesByDateRange(
            ReportTemplateFieldEntity field,
            LocalDate reportStartDate,
            LocalDate reportEndDate,
            Map<DateRange, Set<String>> accumulator
    ) {
        if (field.getChildFields() != null && !field.getChildFields().isEmpty()) {
            for (ReportTemplateFieldEntity child : field.getChildFields()) {
                collectAccountCodesByDateRange(child, reportStartDate, reportEndDate, accumulator);
            }
        } else if (field.getMappingAccounts() != null && !field.getMappingAccounts().isEmpty()) {
            LocalDate effectiveStart = getEffectiveStartDate(field, reportStartDate);
            LocalDate effectiveEnd = getEffectiveEndDate(field, reportStartDate, reportEndDate);
            DateRange range = new DateRange(effectiveStart, effectiveEnd);

            Set<String> codes = accumulator.computeIfAbsent(range, k -> new HashSet<>());
            for (ChartOfAccount coa : field.getMappingAccounts()) {
                codes.add(coa.getId().getCustomerCode());
            }
        }
    }

    private static LocalDate getEffectiveEndDate(ReportTemplateFieldEntity field, LocalDate startDate, LocalDate endDate) {
        LocalDate effectiveEndDate = endDate;
        switch (field.getDateRange()) {
            case ACCUMULATED_START_TO_PREVIOUS_YEAR_END -> effectiveEndDate = LocalDate.of(startDate.getYear() - 1, 12, 31);
            case ACCUMULATED_PREVIOUS_YEAR_TO_PERIOD_END -> effectiveEndDate = LocalDate.of(startDate.getYear() - 1, 12, 31);
        }
        return effectiveEndDate;
    }

    private static LocalDate getEffectiveStartDate(ReportTemplateFieldEntity field, LocalDate startDate) {
        // Adjust date range based on accumulation flags
        LocalDate effectiveStartDate = startDate;
        switch(field.getDateRange()) {
            case ACCUMULATED_START_TO_PERIOD_END -> effectiveStartDate = LocalDate.EPOCH;
            case ACCUMULATED_START_TO_PREVIOUS_YEAR_END ->  effectiveStartDate = LocalDate.EPOCH;
            case ACCUMULATED_YEAR_TO_PERIOD_END -> effectiveStartDate = LocalDate.of(startDate.getYear(), 1, 1);
            case ACCUMULATED_PREVIOUS_YEAR_TO_PERIOD_END -> effectiveStartDate = LocalDate.of(startDate.getYear() - 1, 1, 1);
            case ACCUMULATED_PREVIOUS_YEAR_TO_PREVIOUS_YEAR_END -> effectiveStartDate = LocalDate.of(startDate.getYear() - 1, 1, 1);
        }
        return effectiveStartDate;
    }

    private static BigDecimal addOpeningBalances(Set<ChartOfAccount> chartOfAccounts, LocalDate effectiveStartDate, LocalDate effectiveEndDate, BigDecimal totalAmount) {
        // Add opening balances if within date range
        for (ChartOfAccount coa : chartOfAccounts) {
            var openingBalance = coa.getOpeningBalance();
            if (openingBalance != null && openingBalance.getDate() != null) {
                LocalDate openingDate = openingBalance.getDate();
                // Include opening balance if it's after (or equal to) start date and before (or equal to) end date
                if (!openingDate.isBefore(effectiveStartDate) && !openingDate.isAfter(effectiveEndDate)) {
                    BigDecimal openingAmount = openingBalance.getBalanceLCY() != null
                            ? openingBalance.getBalanceLCY()
                            : BigDecimal.ZERO;

                    // Check balance type - if CREDIT, negate the amount
                    if (openingBalance.getBalanceType() != null
                            && openingBalance.getBalanceType().name().equals("CREDIT")) {
                        openingAmount = openingAmount.negate();
                    }

                    totalAmount = totalAmount.add(openingAmount);
                }
            }
        }
        return totalAmount;
    }

    private LocalDate getReportStartDate(IntervalType intervalType, short period, short year) {
        return switch (intervalType) {
            case MONTH -> LocalDate.of(year, period, 1);
            case QUARTER -> {
                int month = (period - 1) * 3 + 1; // Convert quarter to starting month
                yield LocalDate.of(year, month, 1);
            }
            case YEAR -> LocalDate.of(year, 1, 1);
        };
    }

    private LocalDate getReportEndDate(IntervalType intervalType, LocalDate startDate) {
        return switch (intervalType) {
            case MONTH -> startDate.plusMonths(1).minusDays(1);
            case QUARTER -> startDate.plusMonths(3).minusDays(1);
            case YEAR -> startDate.plusYears(1).minusDays(1);
        };
    }

    public Either<ProblemDetail, ReportResponseDto> publish(ReportIdRequest request) {
        // Row lock, the same one the attested publish takes: without it a plain publish could pass the
        // "already published" and "locked for attestation" checks just as a signed publish commits, and
        // publish the report a second time without its attestation.
        Optional<ReportEntity> reportO = reportRepository.findByOrganisationIdAndIdForUpdate(request.getOrganisationId(), request.getReportId());
        if (reportO.isEmpty()) {
            ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, Constants.REPORT_WITH_ID_S_DOES_NOT_EXIST.formatted(request.getReportId()));
            problem.setTitle(Constants.REPORT_NOT_FOUND);
            return Either.left(problem);
        }
        ReportEntity report = reportO.get();
        if (!report.isReadyToPublish()) {
            ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Report with ID %s is not ready to be published".formatted(request.getReportId()));
            problem.setTitle(Constants.REPORT_NOT_READY_TO_PUBLISH);
            return Either.left(problem);
        }
        if (report.isLedgerDispatchApproved()) {
            ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Report with ID %s has already been published".formatted(request.getReportId()));
            problem.setTitle(Constants.REPORT_ALREADY_PUBLISHED);
            return Either.left(problem);
        }
        Optional<ProblemDetail> lockedForAttestation = reportPublishingLockGuard.checkNotLocked(report.getId());
        if (lockedForAttestation.isPresent()) {
            return Either.left(lockedForAttestation.get());
        }
        Optional<ProblemDetail> attestationRequired = reportAttestationPolicyGuard.checkPlainPublishAllowed(report.getOrganisationId());
        if (attestationRequired.isPresent()) {
            return Either.left(attestationRequired.get());
        }
        report.setReportStandard(report.getReportTemplate().getReportStandard());
        report.setLedgerDispatchApproved(true);
        report.setLedgerDispatchDate(LocalDateTime.now());
        report.setPublishedBy(authenticationUserService.getCurrentUser());
        report = reportRepository.save(report);

        applicationEventPublisher.publishEvent(PublishReportEvent.fromEntity(report));

        return Either.right(reportMapper.toResponseDto(report));

    }

    /**
     * Reprocesses a report to re-evaluate validation rules.
     * For SYSTEM data mode: regenerates field values and re-evaluates validation rules
     * For USER data mode: only re-evaluates validation rules, keeps existing field values
     * Updates the readyToPublish state and failedValidationRules based on current/regenerated field values.
     *
     * @param organisationId The organisation ID
     * @param reportId       The report ID to reprocess
     * @return Either a Problem if the report cannot be found or processed, or the updated ReportResponseDto
     */
    public Either<ProblemDetail, ReportResponseDto> reprocess(String organisationId, String reportId) {
        log.info("Reprocessing report: {}", reportId);

        // Find the report
        Optional<ReportEntity> reportOpt = reportRepository.findByOrganisationIdAndId(organisationId, reportId);
        if (reportOpt.isEmpty()) {
            ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, Constants.REPORT_WITH_ID_S_DOES_NOT_EXIST.formatted(reportId));
            problem.setTitle(Constants.REPORT_NOT_FOUND);
            return Either.left(problem);
        }

        ReportEntity report = reportOpt.get();

        // Check if report is already published - can't reprocess published reports
        if (report.isLedgerDispatchApproved()) {
            ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Cannot reprocess report with ID %s because it has already been published".formatted(reportId));
            problem.setTitle(Constants.REPORT_ALREADY_PUBLISHED);
            return Either.left(problem);
        }

        // Deliberately NOT blocked by a pending vLEI signature (ReportPublishingLockGuard): reprocessing is
        // how corrected accounting data reaches the report, and it must win. If it changes the report, the
        // attested publish fails closed with ATTESTED_CONTENT_CHANGED and the user signs the new figures.

        // Resetting if it's rejected to allow for re-evaluation - user can reject again after reprocessing if it still doesn't pass validation
        report.setRejected(false);
        report.setRejectedBy(null);

        // If data mode is SYSTEM, regenerate field values
        if (report.getDataMode() == DataMode.SYSTEM) {
            log.info("Report {} is SYSTEM mode - regenerating field values", reportId);

            // Validate we have the required information to regenerate
            if (report.getIntervalType() == null || report.getYear() == 0) {
                ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Cannot regenerate fields: intervalType and year are required");
                problem.setTitle(Constants.MISSING_REQUIRED_FIELDS);
                return Either.left(problem);
            }

            // Calculate date range
            LocalDate startDate = getReportStartDate(report.getIntervalType(), report.getPeriod(), report.getYear());
            LocalDate endDate = getReportEndDate(report.getIntervalType(), startDate);

            // Regenerate fields from template
            Map<DateRange, Map<String, BigDecimal>> accountCodesTotalsRange =
                    fetchAccountCodesTotalsRange(report.getReportTemplate().getOrganisationId(), report.getReportTemplate().getFields(), startDate, endDate, false);
            List<ReportFieldDto> regeneratedFields = fillFieldsFromTemplate(
                    report.getReportTemplate().getFields(),
                    startDate,
                    endDate,
                    accountCodesTotalsRange
            );

            // Convert DTOs to entities and update the report
            List<ReportFieldEntity> newFieldEntities = regeneratedFields.stream()
                    .map(reportMapper::toColumnEntity)
                    .toList();

            // Set report reference for all fields recursively
            ReportEntity finalReport = report;
            newFieldEntities.forEach(field -> setReportRecursively(field, finalReport));

            // Update the existing collection
            if (report.getFields() != null) {
                report.getFields().clear();
                report.getFields().addAll(newFieldEntities);
            } else {
                report.setFields(newFieldEntities);
            }

            log.info("Regenerated {} field(s) for report {}", newFieldEntities.size(), reportId);
        } else {
            log.info("Report {} is USER mode - keeping existing field values", reportId);
        }

        // Re-evaluate validation rules (with current or regenerated field values)
        List<ReportTemplateValidationRuleEntity> notPassedValidationRules = findNotPassedValidationRules(report);

        if (!notPassedValidationRules.isEmpty()) {
            report.setFailedValidationRules(notPassedValidationRules);
            report.setReadyToPublish(false);
            log.info("Report {} failed {} validation rule(s)", reportId, notPassedValidationRules.size());
        } else {
            report.setFailedValidationRules(new ArrayList<>());
            report.setReadyToPublish(true);
            log.info("Report {} passed all validation rules", reportId);
        }

        // Save the updated report
        report = reportRepository.save(report);

        return Either.right(reportMapper.toResponseDto(report));
    }

    /**
     * Recursively sets the report reference for the field and all its children.
     * This ensures the report_id is properly populated in the database.
     */
    private void setReportRecursively(ReportFieldEntity field, ReportEntity report) {
        field.setReport(report);
        if (field.getChildFields() != null && !field.getChildFields().isEmpty()) {
            field.getChildFields().forEach(child -> setReportRecursively(child, report));
        }
    }

    public Either<ProblemDetail, ReportResponseDto> reject(ReportIdRequest request) {
        Optional<ReportEntity> reportO = reportRepository.findByOrganisationIdAndId(request.getOrganisationId(), request.getReportId());
        if (reportO.isEmpty()) {
            ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, Constants.REPORT_WITH_ID_S_DOES_NOT_EXIST.formatted(request.getReportId()));
            problem.setTitle(Constants.REPORT_NOT_FOUND);
            return Either.left(problem);
        }
        ReportEntity report = reportO.get();
        if(report.isLedgerDispatchApproved()) {
            ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Report with ID %s has already been published and cannot be rejected".formatted(request.getReportId()));
            problem.setTitle(Constants.REPORT_ALREADY_PUBLISHED);
            return Either.left(problem);
        }

        Optional<ProblemDetail> lockedForAttestation = reportPublishingLockGuard.checkNotLocked(report.getId());
        if (lockedForAttestation.isPresent()) {
            return Either.left(lockedForAttestation.get());
        }

        report.setReadyToPublish(false);
        report.setRejected(true);
        report.setRejectedBy(authenticationUserService.getCurrentUser());
        report = reportRepository.save(report);

        return Either.right(reportMapper.toResponseDto(report));
    }
}
