package dae.pc.simulator.controller;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * Serves the simulator UI, built from simulator/ui into static/simulator, at /simulator. The UI routes in the URL's
 * hash, so only the page itself is forwarded.
 */
@Controller
public class UiController {

    @GetMapping({"/simulator", "/simulator/"})
    public String index() {
        return "forward:/simulator/index.html";
    }
}
