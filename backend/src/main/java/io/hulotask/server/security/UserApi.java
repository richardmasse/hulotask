package io.hulotask.server.security;
import jakarta.servlet.http.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import java.util.*;
@RestController @RequestMapping("/api")public class UserApi {
    private final Users users;private final Access access;
    public UserApi(Users users,Access access){this.users=users;this.access=access;}
    public record Login(String username,String password){}
    @PostMapping("/auth/login")public AppUser login(@RequestBody Login login,HttpServletRequest request,HttpServletResponse response){return users.login(login.username(),login.password(),request.getRemoteAddr(),response,request.isSecure());}
    @GetMapping("/auth/me")public AppUser me(){return access.user();}
    @PostMapping("/auth/logout")@ResponseStatus(HttpStatus.NO_CONTENT)public void logout(HttpServletRequest request,HttpServletResponse response){users.logout(request,response);}
    @GetMapping("/users")public List<AppUser> list(){access.requireAdmin();return users.repository.findAll();}
    @PostMapping("/users")@ResponseStatus(HttpStatus.CREATED)public AppUser create(@RequestBody Users.UserRequest request){access.requireAdmin();return users.save(request,false);}
    @PutMapping("/users/{username}")public AppUser update(@PathVariable String username,@RequestBody Users.UserRequest request){access.requireAdmin();if(!username.equals(request.username()))throw new IllegalArgumentException("Username must match URL");return users.save(request,true);}
}
