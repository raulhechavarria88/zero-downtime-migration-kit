package io.github.raulbite.zdm.punch;

import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/punches")
public class PunchController {

    private final PunchService punches;

    public PunchController(PunchService punches) { this.punches = punches; }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Punch create(@RequestBody PunchRequest request) {
        return punches.create(request);
    }

    @PutMapping("/{id}")
    public Punch correct(@PathVariable long id, @RequestBody PunchRequest request) {
        return punches.correct(id, request);
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable long id) {
        punches.delete(id);
    }

    @GetMapping("/{id}")
    public ResponseEntity<Punch> get(@PathVariable long id) {
        return ResponseEntity.of(punches.find(id));
    }

    @GetMapping
    public List<Punch> byEmployee(@RequestParam String employee, @RequestParam(defaultValue = "20") int limit) {
        return punches.findByEmployee(employee, Math.min(limit, 200));
    }
}
