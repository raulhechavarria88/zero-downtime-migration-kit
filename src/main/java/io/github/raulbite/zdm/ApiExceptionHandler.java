package io.github.raulbite.zdm;

import io.github.raulbite.zdm.batch.JobConflictException;
import io.github.raulbite.zdm.phase.IllegalPhaseChangeException;
import io.github.raulbite.zdm.punch.PunchNotFoundException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
class ApiExceptionHandler {

    @ExceptionHandler(PunchNotFoundException.class)
    ProblemDetail notFound(PunchNotFoundException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
    }

    @ExceptionHandler({IllegalPhaseChangeException.class, JobConflictException.class})
    ProblemDetail conflict(RuntimeException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    }
}
