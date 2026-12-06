package io.leo.idphub.web;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/** Client-side routes of the React app resolve to index.html; /api and static assets are matched first. */
@Controller
public class SpaController {
  @GetMapping({"/", "/projects/**", "/processes/**"})
  public String index() {
    return "forward:/index.html";
  }
}
