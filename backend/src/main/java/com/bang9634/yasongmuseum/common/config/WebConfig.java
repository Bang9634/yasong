package com.bang9634.yasongmuseum.common.config;

import java.io.IOException;

import com.bang9634.yasongmuseum.common.service.AttachmentStorage;
import com.bang9634.yasongmuseum.common.service.UploadStoragePaths;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.resource.PathResourceResolver;

/**
 * Web configuration for handling static resources and SPA routing.
 * This configuration serves static files from the /static/ directory
 * and falls back to index.html for non-API routes to support single-page applications.
 */
@Configuration
@RequiredArgsConstructor
public class WebConfig implements WebMvcConfigurer {

    private final UploadStoragePaths storagePaths;
    private final AttachmentStorage attachmentStorage;

    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        // Serve uploaded files from file system with cache control.
        // Attachments are served only by FileDownloadController; the resolver answers 404 for them.
        // The resolution is not cached, so every request is checked against the current attachment records.
        registry.addResourceHandler("/uploads/**")
                .addResourceLocations(storagePaths.getResourceLocation())
                .setCacheControl(org.springframework.http.CacheControl.maxAge(365, java.util.concurrent.TimeUnit.DAYS))
                .resourceChain(false)
                .addResolver(new PathResourceResolver() {
            @Override
            protected Resource getResource(String resourcePath, Resource location) throws IOException {
                Resource resource = super.getResource(resourcePath, location);
                if (resource == null || !resource.isFile()) {
                    return null;
                }
                return attachmentStorage.isPubliclyServable(resource.getFile().toPath()) ? resource : null;
            }
        });

        // Serve static resources for SPA
        registry.addResourceHandler("/**")
                .addResourceLocations("classpath:/static/")
                .resourceChain(true)
                .addResolver(new PathResourceResolver() {
            @Override
            protected Resource getResource(String resourcePath, Resource location) throws IOException {
                // Exclude paths that start with "api/" or "uploads/"
                if (resourcePath.startsWith("api/") || resourcePath.startsWith("uploads/")) {
                    return null;
                }

                Resource requestedResource = super.getResource(resourcePath, location);
                // Return the resource if it exists and is readable
                if (requestedResource != null) {
                    return requestedResource;
                }

                // Fallback to index.html for SPA routes
                return new ClassPathResource("/static/index.html");
            }
        });
    }

    /**
     * Configure CORS settings to allow requests from frontend development servers and production domain.
     * 
     * @apiNote This is typically used during development to enable communication
     *          between the frontend (e.g., Vite, React) and backend servers.
     */
    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/api/**")
                .allowedOriginPatterns(
                    "http://localhost:*", 
                    "https://yasong.co.kr",
                    "https://www.yasong.co.kr"
                )
                .allowedMethods("GET", "POST", "PUT", "DELETE", "OPTIONS")
                .allowedHeaders("*")
                .allowCredentials(true);
    }
}
